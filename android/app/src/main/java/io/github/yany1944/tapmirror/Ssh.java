package io.github.yany1944.tapmirror;

import android.content.Context;
import android.util.Base64;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Properties;

/**
 * Runs a command on the home router over SSH, to wake the PC from any network. The router's key
 * is learned on the first connection and checked on every later one, before the password is
 * sent, so a fake router can't collect it. It also carries the remote control to the PC when the
 * phone is away from home (see {@link RouterLink}). Logic from limon's limcore-wol (NetworkManager).
 */
final class Ssh {
    private static final int CONNECT_MS = 10_000;
    private static final long EXIT_MS = 8_000;

    private Ssh() {}

    static final class Config {
        String host = "", user = "", password = "", privateKey = "", passphrase = "";
        int port = 22;
        boolean useKey;
    }

    static Config fromPrefs(Prefs p) {
        Config c = new Config();
        c.host = p.sp.getString("ssh_host", "").trim();
        c.port = p.sp.getInt("ssh_port", 22);
        c.user = p.sp.getString("ssh_user", "").trim();
        c.useKey = p.sp.getBoolean("ssh_use_key", false);
        c.password = Secrets.decrypt(p.sp.getString("ssh_password", ""));
        c.privateKey = Secrets.decrypt(p.sp.getString("ssh_key", ""));
        c.passphrase = Secrets.decrypt(p.sp.getString("ssh_passphrase", ""));
        return c;
    }

    /** Runs {@code command} and returns its output. Throws with a message for people on failure. */
    static String exec(Context ctx, Prefs p, Config c, String command) throws Exception {
        Session s = null;
        try {
            s = open(ctx, p, c);
            if (command == null) return s.getServerVersion();
            return run(ctx, s, command);
        } finally {
            if (s != null) s.disconnect();
        }
    }

    /** A connected session to the router (its key checked first). Throws with a message for people. */
    static Session open(Context ctx, Prefs p, Config c) throws Exception {
        if (c.host.isEmpty()) throw new Exception(ctx.getString(R.string.ssh_err_no_host));
        if (c.user.isEmpty()) throw new Exception(ctx.getString(R.string.ssh_err_no_user));
        JSch jsch = new JSch();
        Session s = null;
        try {
            jsch.setHostKeyRepository(new Tofu(p, alias(c)));
            if (c.useKey && !c.privateKey.isEmpty()) {
                jsch.addIdentity("tapmirror", c.privateKey.getBytes(StandardCharsets.UTF_8), null,
                        c.passphrase.isEmpty() ? null : c.passphrase.getBytes(StandardCharsets.UTF_8));
            }
            s = jsch.getSession(c.user, c.host, c.port);
            if (!c.useKey) s.setPassword(c.password.getBytes(StandardCharsets.UTF_8));
            Properties conf = new Properties();
            conf.put("StrictHostKeyChecking", "yes"); // our repository decides, before authentication
            conf.put("PreferredAuthentications", c.useKey ? "publickey" : "password,keyboard-interactive");
            s.setConfig(conf);
            s.connect(CONNECT_MS);
            return s;
        } catch (Exception e) {
            if (s != null) s.disconnect();
            throw friendly(ctx, e);
        }
    }

    /** Runs a command in an open session; its output, or an exception with a message for people. */
    static String run(Context ctx, Session s, String command) throws Exception {
        try {
            ChannelExec ch = (ChannelExec) s.openChannel("exec");
            ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
            ch.setCommand(command);
            ch.setInputStream(null);
            // JSch writes both into memory itself, so a full stderr can't block the command
            ch.setOutputStream(out);
            ch.setErrStream(err);
            ch.connect(CONNECT_MS);
            long until = System.currentTimeMillis() + EXIT_MS;
            while (!ch.isClosed() && System.currentTimeMillis() < until) Thread.sleep(50);
            int status = ch.getExitStatus();
            ch.disconnect();
            String text = (out.toString("UTF-8").trim() + " " + err.toString("UTF-8").trim()).trim();
            if (status != 0) {
                throw new Failed(ctx.getString(R.string.ssh_err_command, text.isEmpty() ? "exit " + status : text));
            }
            return text;
        } catch (Failed f) {
            throw f; // already a message for people
        } catch (Exception e) {
            throw friendly(ctx, e);
        }
    }

    /** JSch names a host on a non-standard port "[host]:port"; keys are kept under that name. */
    private static String alias(Config c) {
        return c.port == 22 ? c.host : "[" + c.host + "]:" + c.port;
    }

    /** The key of the router in the settings is known (from an earlier connection). */
    static boolean known(Prefs p) {
        return new Tofu(p, alias(fromPlainPrefs(p))).known() != null;
    }

    private static Config fromPlainPrefs(Prefs p) {
        Config c = new Config();
        c.host = p.sp.getString("ssh_host", "").trim();
        c.port = p.sp.getInt("ssh_port", 22);
        return c;
    }

    /** Changes when anything about the login does. The secrets stay encrypted. */
    static String settings(Prefs p) {
        StringBuilder s = new StringBuilder();
        for (String k : new String[]{"ssh_host", "ssh_user", "ssh_password", "ssh_key", "ssh_passphrase", "ssh_known"}) {
            s.append(p.sp.getString(k, "")).append('\n');
        }
        return s.append(p.sp.getInt("ssh_port", 22)).append(p.sp.getBoolean("ssh_use_key", false)).toString();
    }

    /** The router refused the login or showed another key: trying again won't help. */
    static boolean isLoginError(Exception e) {
        Throwable c = e.getCause();
        String m = c == null ? "" : String.valueOf(c.getMessage());
        return m.contains("Auth fail") || m.contains("Auth cancel") || m.contains("HostKey") || m.contains("invalid private");
    }

    /** The command ran on the router and reported an error. */
    static boolean isCommandError(Exception e) {
        return e instanceof Failed;
    }

    /** SHA256:... of the router key we trust, or null. */
    static String fingerprint(Prefs p) {
        String k = p.sp.getString("ssh_known", "");
        int sp = k.indexOf(' ');
        if (sp < 0) return null;
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(Base64.decode(k.substring(sp + 1), Base64.NO_WRAP));
            return "SHA256:" + Base64.encodeToString(d, Base64.NO_PADDING | Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    /** The command ran on the router but reported an error. */
    private static final class Failed extends Exception {
        Failed(String m) {
            super(m);
        }
    }

    private static Exception friendly(Context ctx, Exception e) {
        String m = String.valueOf(e.getMessage());
        int id;
        if (m.contains("HostKey has been changed") || m.contains("reject HostKey") || m.contains("HostKeyHasChanged")) id = R.string.ssh_err_key_changed;
        else if (m.contains("Auth fail") || m.contains("Auth cancel")) id = R.string.ssh_err_auth;
        else if (m.contains("timeout") || m.contains("timed out")) id = R.string.ssh_err_timeout;
        else if (m.contains("UnknownHost")) id = R.string.ssh_err_unknown_host;
        else if (m.contains("Connection refused")) id = R.string.ssh_err_refused;
        else if (m.contains("invalid privatekey") || m.contains("invalid private key")) id = R.string.ssh_err_bad_key;
        else return new Exception(m, e);
        return new Exception(ctx.getString(id), e);
    }

    /**
     * Trust on first use: the first key is remembered, a different one later is refused. Giving the
     * remembered key back to JSch also pins its type, so the router can't offer another type next time.
     */
    private static final class Tofu implements HostKeyRepository {
        private final Prefs p;
        private final String alias;

        Tofu(Prefs p, String alias) {
            this.p = p;
            this.alias = alias;
        }

        private byte[] known() {
            String k = p.sp.getString("ssh_known", "");
            int sp = k.indexOf(' ');
            if (sp < 0 || !k.substring(0, sp).equals(alias)) return null; // another host or port: a new place
            return Base64.decode(k.substring(sp + 1), Base64.NO_WRAP);
        }

        @Override
        public int check(String host, byte[] key) {
            if (key == null) return NOT_INCLUDED;
            byte[] known = known();
            if (known == null) {
                p.put("ssh_known", alias + " " + Base64.encodeToString(key, Base64.NO_WRAP));
                return OK;
            }
            return Arrays.equals(known, key) ? OK : CHANGED;
        }

        @Override
        public HostKey[] getHostKey() {
            return getHostKey(null, null);
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            byte[] known = known();
            if (known == null) return new HostKey[0];
            try {
                HostKey k = new HostKey(alias, known);
                if (type != null && !type.isEmpty() && !type.equals(k.getType())) return new HostKey[0];
                return new HostKey[]{k};
            } catch (Exception e) {
                return new HostKey[0];
            }
        }

        @Override
        public void add(HostKey hostkey, UserInfo ui) {
        }

        @Override
        public void remove(String host, String type) {
        }

        @Override
        public void remove(String host, String type, byte[] key) {
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return "tapmirror";
        }
    }
}
