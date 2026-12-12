package com.crystalgraphics.mc.shared;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * JOML, for a Minecraft that ships none, fetched once and put on the game's classpath before anything of ours loads.
 *
 * <p>Minecraft ships JOML from 1.19.3. Below that, a loader that lets a running mod add a jar to its classpath gets it
 * from here: 1.7.10 and Forge 1.8 to 1.12.2 ({@code LaunchClassLoader}), and Fabric ({@code FabricLauncher}). Forge on
 * ModLauncher (1.13.2 to 1.19.2) lets a mod add nothing, so it takes the {@code crystalgraphics-joml} mod instead.</p>
 *
 * <pre>{@code
 * // a mixin config plugin's onLoad: the first code of ours every one of those loaders runs
 * JomlSupply.ensure();
 * }</pre>
 *
 * <ul>
 *   <li>Does nothing where {@code org.joml.Matrix4f} already loads: Minecraft's own, the companion mod, a dev run.</li>
 *   <li>The jar is pinned by sha1 in the engine's {@code download/locations.json} under {@code joml/}, read from this jar,
 *       and kept under {@code crystalgraphics/cache/joml/}: a launch after the first never touches the network.</li>
 *   <li>A miss is downloaded by the engine's own downloader ({@code CgDownloads}: retries, resuming, a dead address repaired
 *       from {@code master}), else by a plain one here, which only knows the jar's addresses.</li>
 *   <li>Never throws. A failure is printed with what to install instead, and the engine then fails at its first use of JOML.</li>
 *   <li>Java 8 and the JDK alone: this module names no loader and no engine class (the downloader is reached by name), and
 *       runs before either is ready.</li>
 * </ul>
 */
public final class JomlSupply {

    private static final String ID = "joml/joml-1.10.5.jar";
    private static final String LOCATIONS = "assets/crystalgraphics/download/locations.json";
    private static final String PROBE = "org/joml/Matrix4f.class";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static boolean done;

    private JomlSupply() {
    }

    /** Makes {@code org.joml} loadable where it is not, once; any thread. */
    public static synchronized void ensure() {
        if (done) return;
        done = true;
        ClassLoader loader = JomlSupply.class.getClassLoader();
        if (loaded(loader)) return;
        if (!canAdd(loader)) {
            System.out.println("[crystalgraphics] JOML is missing and this loader cannot take it at run time: install crystalgraphics-joml-<version>.jar beside this mod");
            return;
        }
        try {
            Pin pin = pin(loader);
            String root = System.getProperty("crystalgraphics.cache.dir");
            File cache = root != null && !root.isEmpty() ? new File(root)
                    : new File(System.getProperty("user.dir"), "crystalgraphics/cache");
            File jar = fetch(pin, new File(cache, "joml"));
            add(loader, jar);
            System.out.println(loaded(loader) ? "[crystalgraphics] JOML added to the classpath from " + jar
                    : "[crystalgraphics] JOML was added from " + jar + " but the loader still cannot find it");
        } catch (Throwable t) {
            System.out.println("[crystalgraphics] JOML could not be made ready (" + t + "): install crystalgraphics-joml-<version>.jar "
                    + "beside this mod, or download " + ID + " from Maven Central and add it to the classpath");
        }
    }

    /**
     * Whether {@code loader} already finds JOML. By the class file as a resource, never by loading the class: LaunchWrapper's
     * {@code LaunchClassLoader} remembers every name it failed to load and refuses it for good, jar added or not.
     */
    static boolean loaded(ClassLoader loader) {
        return loader.getResource(PROBE) != null;
    }

    /** Where to get the jar, and the sha1 it must have. */
    static final class Pin {
        final List<String> urls;
        final String sha1;

        Pin(List<String> urls, String sha1) {
            this.urls = urls;
            this.sha1 = sha1;
        }
    }

    /** The pin the engine's locations file, which this jar carries, lists for JOML. */
    @SuppressWarnings("unchecked")
    static Pin pin(ClassLoader loader) throws IOException {
        InputStream in = loader.getResourceAsStream(LOCATIONS);
        if (in == null) throw new IOException(LOCATIONS + " is not in the jar");
        String text;
        try {
            text = new String(readAll(in), UTF8);
        } finally {
            in.close();
        }
        Map<String, Object> files = (Map<String, Object>) ((Map<String, Object>) Json.parse(text)).get("files");
        Map<String, Object> entry = files == null ? null : (Map<String, Object>) files.get(ID);
        if (entry == null) throw new IOException(ID + " is not pinned");
        List<String> urls = new ArrayList<String>();
        for (Object u : (List<Object>) entry.get("urls")) urls.add((String) u);
        String digest = (String) entry.get("digest");
        if (digest == null || !digest.startsWith("sha1:")) throw new IOException(ID + " has no sha1 pin");
        return new Pin(urls, digest.substring("sha1:".length()));
    }

    /**
     * The jar in {@code directory}, downloaded if it is not there with the pinned sha1; a folder for each pin, so a
     * new version lands beside the old.
     */
    static File fetch(Pin pin, File directory) throws IOException {
        File folder = new File(directory, pin.sha1.substring(0, 12));
        File target = new File(folder, ID.substring(ID.lastIndexOf('/') + 1));
        if (target.isFile() && pin.sha1.equals(sha1(target))) return target;
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("cannot make " + folder);
        if (viaEngine(pin, target)) return target;
        IOException last = null;
        for (String url : pin.urls) {
            for (int attempt = 0; attempt < 2; attempt++) {
                File part = new File(folder, target.getName() + ".part");
                try {
                    download(url, part);
                    if (!pin.sha1.equals(sha1(part))) throw new IOException(url + " served other bytes than the pin");
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    return target;
                } catch (IOException e) {
                    last = e;
                    part.delete();
                }
            }
        }
        throw last != null ? last : new IOException("no address pinned for " + ID);
    }

    /**
     * The engine's downloader ({@code CgDownloads}): its retries, its resuming, and the addresses {@code master}'s
     * {@code locations.json} adds when one has died. Reached by name, since this module cannot compile against the engine,
     * and only on a cache miss, so a normal launch touches none of it. False where it is absent or did not deliver, and
     * the caller downloads by itself.
     */
    private static boolean viaEngine(Pin pin, File target) {
        try {
            Class<?> downloads = Class.forName("com.crystalgraphics.storage.download.CgDownloads", true, JomlSupply.class.getClassLoader());
            Object request = downloads.getMethod("located", String.class).invoke(null, ID);
            Object named = request.getClass().getMethod("named", String.class).invoke(request, "Downloading JOML");
            boolean installed = (Boolean) named.getClass().getMethod("into", Path.class).invoke(named, target.toPath());
            if (installed && target.isFile() && pin.sha1.equals(sha1(target))) {
                System.out.println("[crystalgraphics] JOML downloaded by the engine's downloader");
                return true;
            }
            System.out.println("[crystalgraphics] the engine's downloader did not deliver JOML; downloading it directly");
        } catch (ClassNotFoundException | LinkageError absent) {
            // not in this jar (a test): the direct download below
        } catch (Throwable t) {
            System.out.println("[crystalgraphics] the engine's downloader failed (" + (t.getCause() != null ? t.getCause() : t)
                    + "); downloading JOML directly");
        }
        return false;
    }

    private static void download(String address, File into) throws IOException {
        URLConnection connection = new URL(address).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        InputStream in = connection.getInputStream();
        try {
            OutputStream out = new FileOutputStream(into);
            try {
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            } finally {
                out.close();
            }
        } finally {
            in.close();
            if (connection instanceof HttpURLConnection) ((HttpURLConnection) connection).disconnect();
        }
    }

    private static boolean fabric(ClassLoader loader) {
        return loader.getClass().getName().startsWith("net.fabricmc.");
    }

    /** Whether a jar can be put on {@code loader}'s classpath: Fabric's launcher where it is Knot, else its own {@code addURL}. */
    static boolean canAdd(ClassLoader loader) {
        if (fabric(loader)) return true;
        try {
            loader.getClass().getMethod("addURL", URL.class);
            return true;
        } catch (NoSuchMethodException none) {
            return false;
        }
    }

    /**
     * Puts {@code jar} on {@code loader}'s classpath: Fabric's launcher where the loader is Knot, else the loader's own
     * {@code addURL} (LaunchWrapper's {@code LaunchClassLoader}).
     */
    static void add(ClassLoader loader, File jar) throws Exception {
        if (fabric(loader)) {
            Class<?> base = Class.forName("net.fabricmc.loader.impl.launch.FabricLauncherBase", false, loader);
            Object launcher = base.getMethod("getLauncher").invoke(null);
            Method add = base.getMethod("addToClassPath", Path.class, String[].class);
            add.invoke(launcher, jar.toPath(), new String[0]);
        } else {
            loader.getClass().getMethod("addURL", URL.class).invoke(loader, jar.toURI().toURL());
        }
    }

    private static String sha1(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            InputStream in = Files.newInputStream(file.toPath());
            try {
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
            } finally {
                in.close();
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xFF));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
