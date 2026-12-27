package com.crystalgraphics.util.io;

import com.crystalgraphics.variable.CgVar;
import com.crystalgraphics.platform.service.CgHostResources;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

public class CgIO {

    private static final String ASSETS_PREFIX = "/assets/";
    private static final String DEFAULT_DOMAIN = "crystalgraphics";

    /**
     * Source roots searched before the classpath — how an asset is hot-swapped outside Minecraft.
     *
     * <p><b>Several roots, not one</b>, because one is not enough to develop against. Every project in a
     * composite build keeps its own {@code src/main/resources}, so a single root can serve
     * {@code assets/crystalgui/**} or {@code assets/crystalgraphics/**} but never both — and the one it
     * cannot serve falls back to the classpath, which for a Gradle run is a <em>copy</em> that
     * {@code processResources} made at build time. Editing that project's sources then changes nothing
     * the running process can see, and a reload faithfully re-reads the stale copy and looks broken.</p>
     *
     * <p>A {@link File#pathSeparator}-separated list, tried in order and ahead of the roots a dev run finds itself
     * ({@link CgDevResourceRoots}): what to add, never what to repeat.</p>
     */
    public static final CgVar.Text OVERRIDE_DIRS = CgVar.text("crystalgraphics.resourceOverrideDirs", "",
            CgVar.DEV | CgVar.RESTART, "Source roots searched before the classpath, separated by the platform's path"
                    + " separator and tried in order ahead of the ones a dev run finds itself, so an edited asset is read"
                    + " from its source tree; set, the shader preprocessor caches nothing unless hot reload watches.");
    private static final CgVar.Bool AUTO_OVERRIDE_DIRS = CgVar.bool("crystalgraphics.resourceOverrideDirs.auto", true,
            CgVar.DEV | CgVar.RESTART, "A dev run's own source resource folders as override roots, found from what its"
                    + " launcher passed (CgDevResourceRoots); a production client has none.");
    private static final java.util.List<File> RESOURCE_OVERRIDE_DIRS = parseOverrideDirs();

    private static java.util.List<File> parseOverrideDirs() {
        java.util.Set<File> roots = new LinkedHashSet<>();
        // File.pathSeparator, so a Windows "C:/a;C:/b" splits on ';' and leaves the drive colons alone.
        for (String part : OVERRIDE_DIRS.get().split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            try {
                File dir = new File(trimmed);
                // Dropped rather than kept and probed per lookup: a root that does not exist is a typo or
                // a stale path, and silently missing every file is the confusing version of that.
                if (dir.isDirectory()) roots.add(dir.getCanonicalFile());
                else System.err.println("[CgIO] resource override root is not a directory, ignoring: " + dir);
            } catch (Throwable ignored) {}
        }
        if (AUTO_OVERRIDE_DIRS.get()) roots.addAll(CgDevResourceRoots.discover(System::getProperty, System::getenv));
        return new java.util.ArrayList<>(roots);
    }

    /**
     * The override roots that exist, in the order they are searched: {@code crystalgraphics.resourceOverrideDirs}, then
     * a dev run's own source resource folders ({@link CgDevResourceRoots}); empty in production.
     */
    public static List<File> overrideRoots() {
        return Collections.unmodifiableList(RESOURCE_OVERRIDE_DIRS);
    }

    /**
     * What one thread read while it was open: every asset path asked of {@link #openStream}, found or not, as
     * {@link #normalizePath} gives it. A loader records what it compiled from, so a change to any of those files can
     * find it again ({@code CgAssetReloader.changed}).
     *
     * <pre>{@code
     * try (CgIO.Reads reads = CgIO.recordReads()) {
     *     source = CgIO.loadSource(path);          // and every #include the compile pulls in
     *     compile(source);
     *     dependencies = reads.paths();
     * }
     * }</pre>
     *
     * <ul>
     *   <li>Scopes nest: an inner scope's paths are also its parent's once it closes.</li>
     *   <li>A cache that answers without reading calls {@link #noteRead} for the path it answered, or the file is
     *       missing from what was recorded.</li>
     *   <li>An absolute filesystem path is not recorded: it names no asset.</li>
     * </ul>
     */
    public static final class Reads implements AutoCloseable {
        private final Set<String> paths = new LinkedHashSet<>();
        private final Reads parent;
        private boolean closed;

        private Reads(Reads parent) {
            this.parent = parent;
        }

        /** The paths read so far, normalized. */
        public Set<String> paths() {
            return Collections.unmodifiableSet(paths);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            READS.set(parent);
            if (parent != null) parent.paths.addAll(paths);
        }
    }

    private static final ThreadLocal<Reads> READS = new ThreadLocal<>();

    /** Starts recording what this thread reads, until the scope closes. @see Reads */
    public static Reads recordReads() {
        Reads reads = new Reads(READS.get());
        READS.set(reads);
        return reads;
    }

    /** Records {@code path} as read on this thread, for a cache that answered it without {@link #openStream}. */
    public static void noteRead(String path) {
        Reads reads = READS.get();
        if (reads != null) reads.paths.add(normalizePath(path));
    }

    /** Folders mounted for a namespace, {@link #mount}: copied on write, read on every open. */
    private static volatile Map<String, Path> MOUNTS = Collections.emptyMap();
    private static volatile int mountRevision;

    /**
     * Makes {@code folder} answer for {@code namespace}'s files ({@code <namespace>:<path>} is {@code folder/<path>}),
     * ahead of the override roots and the classpath: a kit's folder, read as Unreal reads a mounted plugin's content.
     *
     * <pre>{@code
     * CgIO.mount("mykit", Paths.get("D:/kits/mykit"));
     * CgIO.openStream("mykit:textures/hero_body.png");   // D:/kits/mykit/textures/hero_body.png
     *
     * // an editor project's resources, read again as they are saved (CgHotReload)
     * CgIO.mount(CgIO.projectNamespace("orrery"), project.resolve("src/main/resources"));
     * CgIO.loadSource("@orrery:ui/styles/orrery.css");
     * }</pre>
     *
     * <ul>
     *   <li>A namespace mounts one folder: mounting it again replaces the folder.</li>
     *   <li>The folder may be inside a jar (a zip file system's path), as a mounted namespace's is.</li>
     *   <li>A file the folder lacks falls through to the other roots, as before, unless it is a project's
     *       ({@link #isProject}): that is its folder's or nobody's.</li>
     *   <li>The folder need not be there yet.</li>
     *   <li>Mounting loads nothing and registers no asset: the folder's files are read when asked for.</li>
     * </ul>
     */
    public static synchronized void mount(String namespace, Path folder) {
        Map<String, Path> next = new HashMap<>(MOUNTS);
        next.put(namespace, folder.toAbsolutePath());
        MOUNTS = Collections.unmodifiableMap(next);
        mountRevision++;
    }

    /**
     * The namespace of the editor project {@code id}: {@code @orrery}. Minecraft allows no {@code @} in a namespace, so no
     * mod can have it, and one installed later cannot take a project's files' names.
     */
    public static String projectNamespace(String id) {
        return PROJECT + id;
    }

    /** Whether {@code namespace} is an editor project's: only its {@link #mount} answers for it. */
    public static boolean isProject(String namespace) {
        return !namespace.isEmpty() && namespace.charAt(0) == PROJECT;
    }

    private static final char PROJECT = '@';

    /** Every folder mounted now, by namespace. Unmodifiable, and never changed: {@link #mountRevision} says when to ask again. */
    public static Map<String, Path> mounts() {
        return MOUNTS;
    }

    /** Takes back what {@link #mount} gave {@code namespace}: its files fall through to the other roots again. */
    public static synchronized void unmount(String namespace) {
        if (!MOUNTS.containsKey(namespace)) return;
        Map<String, Path> next = new HashMap<>(MOUNTS);
        next.remove(namespace);
        MOUNTS = Collections.unmodifiableMap(next);
        mountRevision++;
    }

    /**
     * Moves whenever a folder is mounted or taken back: a cache that remembers a file as missing asks again once it has.
     *
     * <pre>{@code
     * if (missingAt == CgIO.mountRevision()) return null;   // still not there
     * }</pre>
     */
    public static int mountRevision() {
        return mountRevision;
    }

    /** For instant hotswap from filesystem in harness*/
    private static final String ASSETS_HARNESS = "assets/harness/";
    
    /**
     * Normalizes any supported path format to the canonical
     * {@code /assets/{domain}/{rest}} form.
     *
     * <p>Accepted inputs:</p>
     * <ul>
     *   <li>{@code /assets/{modid}/shader/foo.vert} — already canonical, returned as-is</li>
     *   <li>{@code assets/{modid}/shader/foo.vert} — missing leading slash, prepended</li>
     *   <li>{@code {modid}:shader/foo.vert} — ResourceLocation format, expanded</li>
     *   <li>{@code /shader/foo.vert} — domain-relative with leading slash, expanded with default domain (crystalgraphics)</li>
     *   <li>{@code shader/foo.vert} — domain-relative bare, expanded with default domain (crystalgraphics)</li>
     * </ul>
     */
    public static String normalizePath(String path) {
        // Already canonical: /assets/...
        if (path.startsWith(ASSETS_PREFIX)) return path;

        // Without leading slash: assets/...
        if (path.startsWith("assets/")) return "/" + path;

        // ResourceLocation format: domain:rest
        int colon = path.indexOf(':');
        if (colon > 0 && colon < path.length() - 1) {
            String domain = path.substring(0, colon);
            String rest = path.substring(colon + 1);
            return ASSETS_PREFIX + domain + "/" + rest;
        }

        // Domain-relative: /shader/foo.vert or shader/foo.vert
        String bare = path.startsWith("/") ? path.substring(1) : path;
        return ASSETS_PREFIX + DEFAULT_DOMAIN + "/" + bare;
    }
    
    /** Whether a normalized path's {@code ..} climbs above {@code assets/<namespace>/}. */
    private static boolean leavesNamespace(String normalized) {
        int depth = -1;                                          // the namespace itself is depth 0
        for (int start = ASSETS_PREFIX.length(), i = start; i <= normalized.length(); i++) {
            if (i < normalized.length() && normalized.charAt(i) != '/' && normalized.charAt(i) != '\\') continue;
            String part = normalized.substring(start, i);
            start = i + 1;
            if (part.isEmpty() || part.equals(".")) continue;
            // All dots and spaces: Windows trims them, so ".. " climbs as ".." does
            if (part.startsWith("..") && part.replace(".", "").trim().isEmpty()) {
                if (--depth < 0) return true;
            } else {
                depth++;
            }
        }
        return false;
    }

    /**
     * Opens an InputStream for the given path using the same waterfall as
     * {@link #loadSource}: absolute path → harness shortcut → filesystem
     * override roots (in order, see {@link #RESOURCE_OVERRIDE_DIRS}) → MC
     * resource manager → classpath. Returns {@code null} if all resolution
     * strategies fail.
     *
     * <p>A namespaced path stays inside its namespace: one whose {@code ..} climbs out of it answers {@code null}, and
     * a mounted folder gives only the files it holds.</p>
     *
     * @param path any supported path format (see {@link #normalizePath})
     * @return an open InputStream, or {@code null} on failure
     */
    public static InputStream openStream(String path) {
        // 0. Absolute filesystem path.
        //
        // The cheap predicates go FIRST, and that ordering is the whole point rather than tidiness:
        // isFile() is a filesystem stat, while isAbsolute() and startsWith() are answered from the string
        // in memory. Tested the other way round, every namespaced path in the engine -- which is nearly
        // every path -- paid a syscall to discover something already known. Measured on the icon set, this
        // one reorder is a third of the stat traffic in the whole waterfall.
        try {
            if (!path.startsWith(ASSETS_PREFIX)) {
                File absolute = new File(path);
                if (absolute.isAbsolute() && absolute.isFile()) return new FileInputStream(absolute);
            }
        } catch (Throwable ignored) {}

        String normalized = normalizePath(path);
        // A server's files name paths, and ".." would walk them anywhere on this machine
        if (leavesNamespace(normalized)) return null;
        Reads reads = READS.get();
        if (reads != null) reads.paths.add(normalized);

        // 0.1 Harness shortcut
        try {
            if (path.contains(ASSETS_HARNESS))
                return new FileInputStream("src/main/resources/" + path);
        } catch (Throwable ignored) {}

        // 0.5 A folder mounted for its namespace: a kit's own files
        if (!MOUNTS.isEmpty()) {
            String stripped = normalized.substring(ASSETS_PREFIX.length());
            int slash = stripped.indexOf('/');
            Path folder = slash > 0 ? MOUNTS.get(stripped.substring(0, slash)) : null;
            if (folder != null) {
                try {
                    // An absolute remainder ("ns:/x", "ns:C:/x") replaces the folder when resolved
                    Path file = folder.resolve(stripped.substring(slash + 1)).normalize();
                    if (file.startsWith(folder.normalize()) && Files.isRegularFile(file)) return Files.newInputStream(file);
                } catch (Throwable ignored) {}
            }
        }
        // Nothing a mod, a pack or a server holds answers for a project
        if (isProject(normalized.substring(ASSETS_PREFIX.length()))) return null;

        // 1. Filesystem override — every configured source root, in order.
        if (!RESOURCE_OVERRIDE_DIRS.isEmpty()) {
            String fsPath = normalized.startsWith("/") ? normalized.substring(1) : normalized;
            for (File root : RESOURCE_OVERRIDE_DIRS) {
                try {
                    File file = new File(root, fsPath);
                    if (file.isFile()) return new FileInputStream(file);
                } catch (Throwable ignored) {}
            }
        }

        // 2. The host's resource packs; nothing without a host, which falls through to the classpath
        try {
            String stripped = normalized.substring(ASSETS_PREFIX.length());
            int slash = stripped.indexOf('/');
            if (slash > 0) {
                InputStream stream = CgHostResources.open(stripped.substring(0, slash), stripped.substring(slash + 1));
                if (stream != null) return stream;
            }
        } catch (Throwable ignored) {}

        // 3. Classpath fallback — THROUGH SEVERAL LOADERS, because ours is not the only module.
        //
        // `CgIO.class` lives in CrystalGraphics and nearly every asset it is asked for lives in a
        // CONSUMER (assets/crystalgui/**) -- and the two are not loaded by the same thing. Measured on a
        // Forge 1.20.1 client: graphicsCore.jar is on the legacy classpath, while the consumer's classes
        // and resources reach the game only through `-Dfml.modFolders`, which is the mod's own loader.
        // So CgIO's loader cannot see them at all, and the context loader is the one that can.
        //
        // Invisible for as long as step 2 covers the consumer's assets. Minecraft 1.20 is where it stops
        // covering them: ResourceLocation refuses any path character outside [a-z0-9_.-/], so every asset
        // with a CAPITAL in its name throws up there, is swallowed, and arrives here -- to be missed
        // again. Measured over one client run, the correlation was exact and had no exceptions:
        // JetBrainsMono-Regular.ttf, statusError.svg and dropdownGutter.svg all failed while show.svg,
        // markdown.svg and folder.svg all loaded. The editor's font is one of the casualties, so the
        // whole editor draws no text and no gutter -- which reads as a rendering fault rather than a
        // missing file.
        //
        // 1.7.10 never validated the case and the harness registers no resource service at all, so on
        // both of those every asset is found at this step and neither can see the gap.
        InputStream fromModule = CgIO.class.getResourceAsStream(normalized);
        if (fromModule != null) return fromModule;

        String relative = normalized.startsWith("/") ? normalized.substring(1) : normalized;
        for (ClassLoader loader : new ClassLoader[] {
                Thread.currentThread().getContextClassLoader(), CgIO.class.getClassLoader() }) {
            if (loader == null) continue;
            try {
                InputStream stream = loader.getResourceAsStream(relative);
                if (stream != null) return stream;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * Every resource under {@code assets/<namespace>/<directory>/} and its subdirectories whose name ends in
     * {@code extension}, as paths {@link #loadSource} takes, sorted. From the folder mounted for the namespace, and from
     * the classpath, directories and jars alike, unless it is a project's; a resource pack's are not listed.
     *
     * <pre>{@code
     * for (String path : CgIO.list("crystalgraphics", "shaders", ".compute")) CgCompute.load(path);
     * }</pre>
     */
    public static List<String> list(String namespace, String directory, String extension) {
        String prefix = "assets/" + namespace + "/" + directory + "/";
        TreeSet<String> out = new TreeSet<>();
        try {
            Path mounted = MOUNTS.get(namespace);
            Path held = mounted == null ? null : mounted.resolve(directory).normalize();
            if (held != null && held.startsWith(mounted.normalize()) && Files.isDirectory(held)) {
                listInto(out, namespace, directory, held, extension);
            }
            if (isProject(namespace)) return new ArrayList<>(out);
            ClassLoader loader = CgIO.class.getClassLoader();
            for (Enumeration<URL> roots = loader.getResources(prefix); roots.hasMoreElements(); ) {
                URL root = roots.nextElement();
                if ("file".equals(root.getProtocol())) {
                    listInto(out, namespace, directory, Paths.get(root.toURI()), extension);
                } else if ("jar".equals(root.getProtocol())) {
                    String spec = root.getPath();
                    try (JarFile jar = new JarFile(new File(new URL(spec.substring(0, spec.indexOf('!'))).toURI()))) {
                        for (Enumeration<JarEntry> e = jar.entries(); e.hasMoreElements(); ) {
                            String name = e.nextElement().getName();
                            if (name.startsWith(prefix) && name.endsWith(extension)) {
                                out.add(namespace + ":" + directory + "/" + name.substring(prefix.length()));
                            }
                        }
                    }
                }
            }
        } catch (IOException | URISyntaxException e) {
            throw new IllegalStateException("Listing " + prefix + " failed", e);
        }
        return new ArrayList<>(out);
    }

    private static void listInto(Set<String> out, String namespace, String directory, Path folder, String extension)
            throws IOException {
        try (Stream<Path> walk = Files.walk(folder)) {
            walk.filter(f -> f.toString().endsWith(extension)).forEach(f -> out.add(namespace + ":" + directory
                    + "/" + folder.relativize(f).toString().replace(File.separatorChar, '/')));
        }
    }

    public static String loadSource(String path) {
        try (InputStream in = openStream(path)) {
            if (in == null) return null;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) != -1) baos.write(chunk, 0, n);
            return baos.toString("UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

}
