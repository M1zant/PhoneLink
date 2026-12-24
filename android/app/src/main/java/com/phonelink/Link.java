package com.phonelink;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Соединение с ПК. Без Android-зависимостей, чтобы тестировать обычной Java. */
public final class Link {
    public static final int HELLO = 1, AUTH = 2, AUTH_OK = 3, AUTH_FAIL = 4;
    public static final int PC_FRAME = 10, STREAM = 11, PC_ACK = 12, PC_INPUT = 20;
    public static final int PHONE_FRAME = 30, PHONE_STATE = 31, PHONE_ACK = 32, PHONE_INPUT = 33;
    public static final int FILE_BEGIN = 40, FILE_CHUNK = 41, FILE_END = 42, FILE_RESULT = 43;
    public static final int PING = 50;
    public static final int PORT = 47800;
    private static final int MAX_LEN = 8 * 1024 * 1024;

    public interface Listener {
        default void onStatus(boolean connected, String message) {}
        default void onPcFrame(byte[] jpeg) {}
        default void onPhoneInput(String json) {}
        default void onPhoneAck() {}
        default void onMessage(String text) {}
    }

    public interface Incoming {
        OutputStream stream();
        void commit() throws IOException;
        void abort();
    }

    public interface FileStore {
        Incoming create(String name) throws IOException;
    }

    private static final Link INSTANCE = new Link();

    public static Link get() {
        return INSTANCE;
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Object fileLock = new Object();
    private volatile Session session;
    public volatile FileStore store;

    private static final class Session {
        Socket socket;
        DataInputStream in;
        DataOutputStream out;
        Incoming incoming;
        String incomingName;
        long expected, received;
        boolean failed;

        synchronized void write(int type, byte[] data, int length) throws IOException {
            out.writeByte(type);
            out.writeInt(length);
            out.write(data, 0, length);
            out.flush();
        }
    }

    public void add(Listener l) {
        listeners.addIfAbsent(l);
    }

    public void remove(Listener l) {
        listeners.remove(l);
    }

    public boolean connected() {
        return session != null;
    }

    /** Блокирующий вызов: только из фонового потока. */
    public void connect(String host, int port, String code) throws IOException {
        disconnect();
        Session s = new Session();
        s.socket = new Socket();
        try {
            s.socket.connect(new InetSocketAddress(host, port), 5000);
            s.socket.setSoTimeout(20000);
            s.socket.setTcpNoDelay(true);
            s.in = new DataInputStream(s.socket.getInputStream());
            s.out = new DataOutputStream(new BufferedOutputStream(s.socket.getOutputStream(), 65536));
            if (s.in.readUnsignedByte() != HELLO) throw new IOException("это не PhoneLink");
            int length = s.in.readInt();
            if (length != 16) throw new IOException("это не PhoneLink");
            byte[] nonce = new byte[16];
            s.in.readFully(nonce);
            byte[] digest = digest(code, nonce);
            s.write(AUTH, digest, digest.length);
            int answer = s.in.readUnsignedByte();
            s.in.readInt();
            if (answer != AUTH_OK) throw new IOException("неверный код");
        } catch (IOException e) {
            close(s);
            throw e;
        }
        session = s;
        new Thread(() -> read(s), "link-read").start();
        new Thread(() -> ping(s), "link-ping").start();
        for (Listener l : listeners) l.onStatus(true, "Подключено");
    }

    private static byte[] digest(String code, byte[] nonce) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(nonce);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    public void disconnect() {
        Session s = session;
        if (s != null) drop(s, "Отключено");
    }

    private synchronized void drop(Session s, String message) {
        close(s);
        if (session != s) return;
        session = null;
        for (Listener l : listeners) l.onStatus(false, message);
    }

    private static void close(Session s) {
        try {
            s.socket.close();
        } catch (IOException ignored) {
        }
    }

    /** Отправка из текущего фонового потока. */
    public boolean send(int type, byte[] data, int length) {
        Session s = session;
        return s != null && sendTo(s, type, data, length);
    }

    private boolean sendTo(Session s, int type, byte[] data, int length) {
        try {
            s.write(type, data, length);
            return true;
        } catch (IOException e) {
            drop(s, "Связь потеряна");
            return false;
        }
    }

    /** Отправка из потока интерфейса. */
    public void post(int type, byte[] data) {
        sender.execute(() -> send(type, data, data.length));
    }

    public void post(int type, String text) {
        post(type, text.getBytes(StandardCharsets.UTF_8));
    }

    private void ping(Session s) {
        while (session == s) {
            if (!sendTo(s, PING, new byte[0], 0)) return;
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void read(Session s) {
        try {
            while (session == s) {
                int type = s.in.readUnsignedByte();
                int length = s.in.readInt();
                if (length < 0 || length > MAX_LEN) throw new IOException("плохие данные");
                byte[] data = new byte[length];
                s.in.readFully(data);
                handle(s, type, data);
            }
        } catch (IOException e) {
            drop(s, "Связь потеряна");
        } finally {
            if (s.incoming != null) s.incoming.abort();
            s.incoming = null;
        }
    }

    private void handle(Session s, int type, byte[] data) {
        if (type == PC_FRAME) {
            for (Listener l : listeners) l.onPcFrame(data);
        } else if (type == PHONE_INPUT) {
            String json = new String(data, StandardCharsets.UTF_8);
            for (Listener l : listeners) l.onPhoneInput(json);
        } else if (type == PHONE_ACK) {
            for (Listener l : listeners) l.onPhoneAck();
        } else if (type == FILE_BEGIN && data.length >= 8) {
            if (s.incoming != null) s.incoming.abort();
            s.incoming = null;
            s.expected = ByteBuffer.wrap(data, 0, 8).getLong();
            s.incomingName = safeName(new String(data, 8, data.length - 8, StandardCharsets.UTF_8));
            s.received = 0;
            s.failed = false;
            try {
                if (store == null) throw new IOException("нет хранилища");
                s.incoming = store.create(s.incomingName);
            } catch (IOException | RuntimeException e) {
                s.failed = true;
            }
        } else if (type == FILE_CHUNK && s.incoming != null && !s.failed) {
            try {
                s.incoming.stream().write(data);
                s.received += data.length;
            } catch (IOException e) {
                s.failed = true;
            }
        } else if (type == FILE_END && s.incomingName != null) {
            finishFile(s, data.length > 0 && data[0] == 1);
        } else if (type == FILE_RESULT && data.length >= 1) {
            String name = new String(data, 1, data.length - 1, StandardCharsets.UTF_8);
            message((data[0] == 1 ? "ПК получил файл " : "ПК не смог сохранить ") + name);
        }
    }

    private void finishFile(Session s, boolean senderOk) {
        boolean ok = senderOk && !s.failed && s.incoming != null && s.received == s.expected;
        if (s.incoming != null) {
            try {
                if (ok) s.incoming.commit();
                else s.incoming.abort();
            } catch (IOException | RuntimeException e) {
                s.incoming.abort();
                ok = false;
            }
        }
        byte[] name = s.incomingName.getBytes(StandardCharsets.UTF_8);
        byte[] reply = new byte[name.length + 1];
        reply[0] = (byte) (ok ? 1 : 0);
        System.arraycopy(name, 0, reply, 1, name.length);
        message((ok ? "Получен файл " : "Не удалось получить ") + s.incomingName);
        s.incoming = null;
        s.incomingName = null;
        post(FILE_RESULT, reply);
    }

    private void message(String text) {
        for (Listener l : listeners) l.onMessage(text);
    }

    /** Отправка файла на ПК. Поток in закрывается. Только из фонового потока. */
    public void sendFile(String name, long size, InputStream in) {
        synchronized (fileLock) {
            try (InputStream input = in) {
                Session s = session;
                if (s == null) return;
                byte[] n = name.getBytes(StandardCharsets.UTF_8);
                ByteBuffer head = ByteBuffer.allocate(8 + n.length).putLong(size).put(n);
                if (!sendTo(s, FILE_BEGIN, head.array(), head.capacity())) return;
                boolean ok = true;
                byte[] buffer = new byte[65536];
                try {
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (!sendTo(s, FILE_CHUNK, buffer, count)) return;
                    }
                } catch (IOException e) {
                    ok = false;
                }
                sendTo(s, FILE_END, new byte[] {(byte) (ok ? 1 : 0)}, 1);
            } catch (IOException e) {
                message("Не удалось прочитать файл");
            }
        }
    }

    public static String safeName(String name) {
        String n = name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).replaceAll("[<>:\"|?*\\x00-\\x1f]", "_").trim();
        if (n.isEmpty() || n.startsWith("..")) n = "file";
        return n.length() > 120 ? n.substring(n.length() - 120) : n;
    }
}
