package cgbuildlogic

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Shares the host classes that every Minecraft version compiles identically.
 *
 * <p>Each node (a loader at a version) ships its host under a package of its own, `<prefix>/<loader>/v<digits>/`,
 * so that sixty-odd compiled copies can sit in one jar. Most of those copies differ only in that package name.
 * This keeps one copy of each distinct class, rewrites the references of the rest to point at it, and drops the
 * copies. A class is shared only if its bytes are equal once its own node's package is blanked, and the classes it
 * names are shared the same way: otherwise it names a class of its own node, and has to stay one.</p>
 *
 * <pre>{@code
 * val result = NodeDedupe.run(mergedJar, outJar, "com/crystalgraphics/mc/modern")
 * // result.dropped classes are gone; result.keep maps every original class to the one that stands for it
 * }</pre>
 *
 * <h3>What stays put</h3>
 * <ul>
 *   <li>**Anything a descriptor names**: a class or package named by a non-class entry (the variant table, the
 *       manifest, a mixin config, `fabric.mod.json`) keeps its name, and so does everything in a `mixin` package.</li>
 *   <li>**A class and its nested classes** stay in one package: a nest must share one.</li>
 * </ul>
 *
 * <h3>What sharing changes, and what stops it hurting</h3>
 * <p>Two classes that were one package's may end up in two, so a reference that used package access would fail with
 * an `IllegalAccessError`. Each class or member that a kept copy reaches across its new package is made public, as
 * ProGuard's access modification does. A package-private method overridden by a subclass that left its package would
 * stop being overridden, so it is made public too. [verify] then re-reads the result and fails on a reference that
 * does not resolve, an access that is not allowed, or an override that changed meaning.</p>
 *
 * <p>**Names built from pieces are not seen.** A class named by a string assembled at run time keeps working only
 * if nothing rewrote it, and nothing here can tell. None exists in the host today; one would be found by
 * [verify] only if it named a class that no longer exists.</p>
 */
object NodeDedupe {

    /** What a run did. [keep] maps every original class's internal name to the name of the copy that stands for it. */
    class Result(val classes: Int, val dropped: Int, val pinned: Int, val widenedClasses: Int, val widenedMembers: Int, val keep: Map<String, String>)

    /** One loader at one Minecraft version. Ordered by version, then loader, which decides which copy is kept. */
    private data class Node(val loader: String, val version: Int) : Comparable<Node> {
        override fun compareTo(other: Node) = compareValuesBy(this, other, { it.version }, { it.loader })
    }

    private data class Key(val node: Node, val rel: String)

    private class Member(val flagsOffset: Int, val access: Int, val name: String, val desc: String)

    /** A class file, read as far as this needs: the constant pool's text, its member references, its flags. */
    private class ClassFile(val data: ByteArray) {
        val count: Int
        val text = HashMap<Int, String>()
        val spans = ArrayList<IntArray>()
        val className = HashMap<Int, Int>()
        val natOf = HashMap<Int, IntArray>()
        val memberRefs = ArrayList<IntArray>()
        val classRefs = ArrayList<Int>()
        val poolEnd: Int
        val superIndex: Int
        val interfaces: IntArray
        val fields = ArrayList<Member>()
        val methods = ArrayList<Member>()

        init {
            val b = ByteBuffer.wrap(data)
            count = b.getShort(8).toInt() and 0xFFFF
            var p = 10
            var i = 1
            while (i < count) {
                val tag = data[p].toInt()
                if (tag == 1) {
                    val l = b.getShort(p + 1).toInt() and 0xFFFF
                    text[i] = String(data, p + 3, l, ISO_8859_1)
                    spans.add(intArrayOf(i, p, p + 3 + l))
                    p += 3 + l
                } else {
                    when (tag) {
                        7 -> { className[i] = b.getShort(p + 1).toInt() and 0xFFFF; classRefs.add(i) }
                        9, 10, 11 -> memberRefs.add(intArrayOf(i, b.getShort(p + 1).toInt() and 0xFFFF, b.getShort(p + 3).toInt() and 0xFFFF))
                        12 -> natOf[i] = intArrayOf(b.getShort(p + 1).toInt() and 0xFFFF, b.getShort(p + 3).toInt() and 0xFFFF)
                    }
                    p += POOL_SIZE[tag] ?: error("constant pool tag $tag")
                    if (tag == 5 || tag == 6) i++
                }
                i++
            }
            poolEnd = p
            superIndex = b.getShort(p + 4).toInt() and 0xFFFF
            var q = p + 6
            val ni = b.getShort(q).toInt() and 0xFFFF; q += 2
            interfaces = IntArray(ni) { b.getShort(q + 2 * it).toInt() and 0xFFFF }; q += 2 * ni
            for (list in listOf(fields, methods)) {
                val n = b.getShort(q).toInt() and 0xFFFF; q += 2
                repeat(n) {
                    list.add(Member(q, b.getShort(q).toInt() and 0xFFFF, text.getValue(b.getShort(q + 2).toInt() and 0xFFFF),
                        text.getValue(b.getShort(q + 4).toInt() and 0xFFFF)))
                    val attrs = b.getShort(q + 6).toInt() and 0xFFFF; q += 8
                    repeat(attrs) { q += 6 + b.getInt(q + 2) }
                }
            }
        }

        val access get() = ByteBuffer.wrap(data).getShort(poolEnd).toInt() and 0xFFFF

        fun nameOf(classIndex: Int): String = text.getValue(className.getValue(classIndex))

        fun superName(): String? = if (superIndex == 0) null else nameOf(superIndex)

        /** This class with every constant-pool string passed through [fn], and the named flags made public. */
        fun rewrite(fn: (String) -> String, widenClass: Boolean, widenFields: Set<Pair<String, String>>, widenMethods: Set<Pair<String, String>>): ByteArray {
            val out = ByteArrayOutputStream(data.size + 256)
            out.write(data, 0, 10)
            var last = 10
            for ((i, s, e) in spans.map { Triple(it[0], it[1], it[2]) }) {
                val old = text.getValue(i)
                val new = fn(old)
                if (new != old) {
                    out.write(data, last, s - last)
                    val bytes = new.toByteArray(ISO_8859_1)
                    out.write(1); out.write(bytes.size shr 8); out.write(bytes.size and 0xFF); out.write(bytes)
                    last = e
                }
            }
            out.write(data, last, data.size - last)
            val result = out.toByteArray()
            val delta = result.size - data.size
            fun widen(offset: Int, member: Boolean) {
                val o = offset + delta
                var a = ((result[o].toInt() and 0xFF) shl 8) or (result[o + 1].toInt() and 0xFF)
                a = if (member) (a and 0x6.inv()) or 1 else a or 1
                result[o] = (a shr 8).toByte(); result[o + 1] = a.toByte()
            }
            if (widenClass) widen(poolEnd, false)
            for (m in fields) if ((m.name to m.desc) in widenFields) widen(m.flagsOffset, true)
            for (m in methods) if ((m.name to m.desc) in widenMethods) widen(m.flagsOffset, true)
            return result
        }

        companion object {
            val POOL_SIZE = mapOf(3 to 5, 4 to 5, 5 to 9, 6 to 9, 7 to 3, 8 to 3, 9 to 5, 10 to 5, 11 to 5, 12 to 5, 15 to 4, 16 to 3, 17 to 5, 18 to 5, 19 to 3, 20 to 3)
        }
    }

    /** The patterns for one prefix: `<prefix>/<loader>/v<digits>/<class>`, in slash or dotted form. */
    private class Patterns(prefix: String) {
        private val head = prefix.split('/').let { it[0] + "([/.])" + it.drop(1).joinToString("\\1") + "\\1" }
        val ref = Regex("$head([a-z]+)\\1v(\\d+)\\1([\\w$]+(?:\\1[\\w$]+)*)")
        val pkg = Regex("$head([a-z]+)\\1v(\\d+)(?:\\1([\\w$]+(?:\\1[\\w$]+)*))?")
        val entry = Regex(Regex.escape(prefix) + "/([a-z]+)/v(\\d+)/(.*)\\.class")
        val path = prefix + "/"
    }

    private fun nodeOf(m: MatchResult) = Node(m.groupValues[2], m.groupValues[3].toInt())

    private fun relOf(m: MatchResult) = m.groupValues[4].replace('.', '/')

    /** The text of a reference to [rel] in [node], in the separator style [sep]. */
    private fun nameIn(m: MatchResult, node: Node, rel: String): String {
        val sep = m.groupValues[1]
        val tail = if (sep == "/") rel else rel.replace('/', '.')
        val start = m.groups[2]!!.range.first - m.range.first
        return m.value.substring(0, start) + node.loader + sep + "v" + node.version + sep + tail
    }

    private fun internalName(p: Patterns, node: Node, rel: String) = p.path + node.loader + "/v" + node.version + "/" + rel

    /**
     * Writes [input] to [output] with the identical per-node classes under [prefix] shared, then checks the result.
     *
     * @throws IllegalStateException when [verify] finds a problem
     */
    fun run(input: File, output: File, prefix: String): Result {
        val pat = Patterns(prefix)
        val classes = LinkedHashMap<Key, ClassFile>()
        ZipFile(input).use { zip ->
            for (e in zip.entries()) {
                val m = pat.entry.matchEntire(e.name) ?: continue
                classes[Key(Node(m.groupValues[1], m.groupValues[2].toInt()), m.groupValues[3])] = ClassFile(zip.getInputStream(e).readBytes())
            }
        }

        // Named by a non-class entry (a descriptor, a manifest, a mixin config): keeps its name
        val pinned = HashSet<Key>()
        val pinnedPackages = HashSet<Key>()
        ZipFile(input).use { zip ->
            for (e in zip.entries()) {
                if (e.isDirectory || e.name.endsWith(".class") || e.size > 2_000_000) continue
                val text = String(zip.getInputStream(e).readBytes(), ISO_8859_1)
                for (m in pat.pkg.findAll(text)) {
                    val rel = (m.groups[4]?.value ?: "").replace('.', '/')
                    val key = Key(Node(m.groupValues[2], m.groupValues[3].toInt()), rel)
                    (if (key in classes) pinned else pinnedPackages).add(key)
                }
            }
        }
        for (k in classes.keys) {
            val pk = k.rel.substringBeforeLast('/', "")
            if (Key(k.node, pk) in pinnedPackages || "mixin" in pk.split('/')) pinned.add(k)
        }

        class Info(val h0: ByteArray, val refs: Set<String>, val foreign: Boolean)
        val info = HashMap<Key, Info>()
        for ((k, c) in classes) {
            val refs = HashSet<String>()
            var foreign = false
            val h = MessageDigest.getInstance("SHA-1")
            for (s in c.spans) {
                val u = c.text.getValue(s[0])
                for (m in pat.ref.findAll(u)) {
                    if (nodeOf(m) == k.node) { if (Key(k.node, relOf(m)) in classes) refs.add(relOf(m)) } else foreign = true
                }
                h.update(pat.ref.replace(u) { m ->
                    if (nodeOf(m) == k.node) m.value.substring(0, m.groups[2]!!.range.first - m.range.first) + "@NODE" + m.groupValues[1] + m.groupValues[4] else m.value
                }.toByteArray(ISO_8859_1))
                h.update(0)
            }
            h.update(c.data, c.poolEnd, c.data.size - c.poolEnd)
            h.update(byteArrayOf((c.count shr 8).toByte(), c.count.toByte()))
            info[k] = Info(h.digest(), refs, foreign)
        }

        // Groups: classes whose bytes and whose same-node references are all equal; refined until stable.
        val forced = HashSet<Key>(classes.keys.filter { it in pinned || info.getValue(it).foreign })
        var colors: Map<Key, String> = emptyMap()
        var groups: Map<Pair<String, String>, List<Node>> = emptyMap()
        var canon: Map<Pair<String, String>, Node> = emptyMap()
        fun top(rel: String) = rel.substringBefore('$')
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        while (true) {
            var cur = classes.keys.associateWith { k ->
                val h = MessageDigest.getInstance("SHA-1")
                h.update(info.getValue(k).h0)
                if (k in forced) h.update("${k.node}/${k.rel}".toByteArray())
                hex(h.digest())
            }
            var last = -1
            while (true) {
                val next = classes.keys.associateWith { k ->
                    val h = MessageDigest.getInstance("SHA-1")
                    h.update(cur.getValue(k).toByteArray())
                    for (r in info.getValue(k).refs.sorted()) { h.update(r.toByteArray()); h.update(cur.getValue(Key(k.node, r)).toByteArray()) }
                    hex(h.digest())
                }
                val n = next.entries.map { it.key.rel to it.value }.toSet().size
                cur = next
                if (n == last) break
                last = n
            }
            colors = cur
            groups = classes.keys.groupBy({ it.rel to colors.getValue(it) }, { it.node })
            // A class and its nested classes are one unit: one package for all of them, so one kept node
            val parent = HashMap<Pair<String, String>, Pair<String, String>>()
            fun find(a: Pair<String, String>): Pair<String, String> {
                var x = a
                while (parent.getOrPut(x) { x } != x) { parent[x] = parent.getValue(parent.getValue(x)); x = parent.getValue(x) }
                return x
            }
            for (k in classes.keys) {
                val own = k.rel to colors.getValue(k)
                val t = Key(k.node, top(k.rel))
                if (t in classes) { val a = find(own); val b = find(t.rel to colors.getValue(t)); if (a != b) parent[a] = b }
            }
            val comps = groups.keys.groupBy { find(it) }
            val chosen = HashMap<Pair<String, String>, Node>()
            var bad = 0
            for ((_, gs) in comps) {
                var common: Set<Node>? = null
                for (g in gs) common = if (common == null) groups.getValue(g).toSet() else common.intersect(groups.getValue(g).toSet())
                if (common!!.isNotEmpty()) { val c0 = common.min(); for (g in gs) chosen[g] = c0 } else {
                    bad++
                    for (g in gs) for (n in groups.getValue(g)) forced.add(Key(n, g.first))
                }
            }
            canon = chosen
            if (bad == 0) break
        }

        val keep = HashMap<Key, Key>()
        for (k in classes.keys) keep[k] = Key(canon.getValue(k.rel to colors.getValue(k)), k.rel)
        val dropped = classes.keys.filter { keep.getValue(it).node != it.node }.toSet()
        fun pkgOf(k: Key) = k.node to k.rel.substringBeforeLast('/', "")

        fun rewrite(u: String, node: Node): String = pat.ref.replace(u) { m ->
            val k = Key(nodeOf(m), relOf(m))
            val to = keep[k] ?: return@replace m.value
            nameIn(m, to.node, k.rel)
        }

        // Members keyed by their names and descriptors as kept: a descriptor names this node's classes by this node's package
        val fieldKeys = HashMap<Key, Map<Pair<String, String>, Pair<String, String>>>()
        val methodKeys = HashMap<Key, Map<Pair<String, String>, Pair<String, String>>>()
        for ((k, c) in classes) {
            fieldKeys[k] = c.fields.associate { (rewrite(it.name, k.node) to rewrite(it.desc, k.node)) to (it.name to it.desc) }
            methodKeys[k] = c.methods.associate { (rewrite(it.name, k.node) to rewrite(it.desc, k.node)) to (it.name to it.desc) }
        }
        fun chain(node: Node, rel: String): List<String> {
            val out = ArrayList<String>()
            var cur: String? = rel
            repeat(16) {
                val c = cur?.let { classes[Key(node, it)] } ?: return out
                out.add(cur!!)
                val sup = c.superName()
                cur = if (sup != null && sup.startsWith(pat.path + node.loader + "/v" + node.version + "/")) sup.substring((pat.path + node.loader + "/v" + node.version + "/").length) else null
            }
            return out
        }

        val widenClass = HashSet<Key>()
        val widenFields = HashMap<Key, MutableSet<Pair<String, String>>>()
        val widenMethods = HashMap<Key, MutableSet<Pair<String, String>>>()
        for ((k, c) in classes) {
            if (k in dropped) continue
            val here = pkgOf(keep.getValue(k))
            val nodePath = pat.path + k.node.loader + "/v" + k.node.version + "/"
            for (r in info.getValue(k).refs) {
                val tgt = keep.getValue(Key(k.node, r))
                if (r != k.rel && pkgOf(tgt) != here) widenClass.add(tgt)
            }
            for (ref in c.memberRefs) {
                val owner = c.nameOf(ref[1])
                if (!owner.startsWith(nodePath)) continue
                val orel = owner.substring(nodePath.length)
                if (Key(k.node, orel) !in classes) continue
                val nat = c.natOf.getValue(ref[2])
                val mk = rewrite(c.text.getValue(nat[0]), k.node) to rewrite(c.text.getValue(nat[1]), k.node)
                val isField = !c.text.getValue(nat[1]).startsWith("(")
                for (dr in chain(k.node, orel)) {
                    val table = if (isField) fieldKeys else methodKeys
                    if (mk in table.getValue(Key(k.node, dr))) {
                        val tgt = keep.getValue(Key(k.node, dr))
                        if (pkgOf(tgt) != here && dr != k.rel) (if (isField) widenFields else widenMethods).getOrPut(tgt) { HashSet() }.add(mk)
                        break
                    }
                }
            }
            // A subclass that left its ancestor's package stops overriding that ancestor's package-private methods
            for (anc in chain(k.node, k.rel).drop(1)) {
                val ak = Key(k.node, anc)
                if (pkgOf(keep.getValue(ak)) != here) {
                    for (mk in methodKeys.getValue(ak).keys) if (mk.first != "<init>" && mk in methodKeys.getValue(k)) widenMethods.getOrPut(keep.getValue(ak)) { HashSet() }.add(mk)
                }
            }
        }

        val keepNames = LinkedHashMap<String, String>()
        for ((k, v) in keep) keepNames[internalName(pat, k.node, k.rel)] = internalName(pat, v.node, v.rel)

        output.parentFile?.mkdirs()
        ZipFile(input).use { zip ->
            ZipOutputStream(output.outputStream().buffered()).use { zo ->
                zo.setLevel(Deflater.BEST_SPEED)
                for (e in zip.entries()) {
                    val m = pat.entry.matchEntire(e.name)
                    var data = zip.getInputStream(e).readBytes()
                    if (m != null) {
                        val k = Key(Node(m.groupValues[1], m.groupValues[2].toInt()), m.groupValues[3])
                        if (k in dropped) continue
                        val c = classes.getValue(k)
                        data = c.rewrite({ rewrite(it, k.node) }, k in widenClass,
                            widenFields[k].orEmpty().mapNotNull { fieldKeys.getValue(k)[it] }.toSet(),
                            widenMethods[k].orEmpty().mapNotNull { methodKeys.getValue(k)[it] }.toSet())
                    }
                    val ne = ZipEntry(e.name)
                    ne.time = ZIP_TIME
                    zo.putNextEntry(ne); zo.write(data); zo.closeEntry()
                }
            }
        }
        val problems = verify(input, output, prefix, keepNames)
        check(problems.isEmpty()) { "NodeDedupe: ${problems.size} problems, e.g.\n  " + problems.take(10).joinToString("\n  ") }
        return Result(classes.size, dropped.size, pinned.size, widenClass.size,
            widenFields.values.sumOf { it.size } + widenMethods.values.sumOf { it.size }, keepNames)
    }

    /**
     * Re-reads [output] against [original] and returns what is wrong with it: a reference to a class that is not
     * there, an access across packages that its target does not allow, an override whose meaning changed, or a
     * nest split over two packages. Empty when the result is sound.
     *
     * @param keep original class → kept class, as in [Result.keep]
     */
    fun verify(original: File, output: File, prefix: String, keep: Map<String, String>): List<String> {
        val pat = Patterns(prefix)
        fun load(f: File): Map<String, ClassFile> = ZipFile(f).use { zip ->
            zip.entries().asSequence().filter { pat.entry.matches(it.name) }
                .associate { it.name.removeSuffix(".class") to ClassFile(zip.getInputStream(it).readBytes()) }
        }
        val old = load(original)
        val new = load(output)
        val problems = ArrayList<String>()
        fun pkg(n: String) = n.substringBeforeLast('/')

        fun declaring(owner: String, name: String, desc: String, field: Boolean): String? {
            var cur: String? = owner
            repeat(12) {
                val c = cur?.let { new[it] } ?: return null
                if ((if (field) c.fields else c.methods).any { it.name == name && it.desc == desc }) return cur
                cur = c.superName()
            }
            return null
        }
        for ((name, c) in new) {
            for (s in c.spans) for (m in pat.ref.findAll(c.text.getValue(s[0]))) {
                val rel = relOf(m)
                val full = internalName(pat, nodeOf(m), rel)
                val last = rel.substringAfterLast('/')
                if (m.groupValues[1] == "/" && full !in new && (last.first().isUpperCase() || '$' in rel)) problems.add("missing class $full, named in $name")
            }
            for (i in c.classRefs) {
                val t = c.nameOf(i).trimStart('[').let { if (it.startsWith("L") && it.endsWith(";")) it.substring(1, it.length - 1) else it }
                if (!t.startsWith(pat.path) || !Regex("/v\\d+/").containsMatchIn(t)) continue
                val tc = new[t]
                if (tc == null) problems.add("missing class $t, named in $name")
                else if (pkg(t) != pkg(name) && tc.access and 1 == 0) problems.add("$name uses $t, which is not public")
            }
            for (ref in c.memberRefs) {
                val owner = c.nameOf(ref[1])
                if (owner !in new) continue
                val nat = c.natOf.getValue(ref[2])
                val mn = c.text.getValue(nat[0]); val md = c.text.getValue(nat[1])
                val dc = declaring(owner, mn, md, !md.startsWith("(")) ?: continue
                val member = (if (!md.startsWith("(")) new.getValue(dc).fields else new.getValue(dc).methods).first { it.name == mn && it.desc == md }
                if (pkg(dc) != pkg(name) && dc != name && member.access and 1 == 0) problems.add("$name uses $dc.$mn$md, which is not public")
            }
            val top = name.substringBefore('$')
            if (top != name && top in new && pkg(top) != pkg(name)) problems.add("$name is nested in $top but in another package")
        }
        for ((n, c) in old) {
            val kept = keep[n]
            if (kept == null || kept !in new) { problems.add("$n has no kept copy"); continue }
            val ancestors = ArrayList<String>()
            var cur = c.superName()
            while (cur != null && cur in old) { ancestors.add(cur); cur = old.getValue(cur).superName() }
            for ((idx, m) in c.methods.withIndex()) {
                if (m.name == "<init>" || m.name == "<clinit>" || m.access and 0xA != 0) continue
                for (w in ancestors) {
                    val wc = old.getValue(w)
                    val hit = wc.methods.indexOfFirst { it.name == m.name && it.desc == m.desc }
                    if (hit < 0 || wc.methods[hit].access and 0xA != 0) continue
                    val before = wc.methods[hit].access and 5 != 0 || pkg(n) == pkg(w)
                    val kw = keep.getValue(w)
                    val after = new.getValue(kw).methods[hit].access and 5 != 0 || pkg(kept) == pkg(kw)
                    if (before != after) problems.add("$n.${m.name}: whether it overrides $w changed")
                    break
                }
            }
        }
        return problems
    }

    /** Entries get one fixed time, so a rerun writes the same bytes. */
    private const val ZIP_TIME = 315532800000L + 86400000L * 31
}
