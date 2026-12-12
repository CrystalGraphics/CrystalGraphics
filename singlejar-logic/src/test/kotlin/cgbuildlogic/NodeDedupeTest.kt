package cgbuildlogic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * [NodeDedupe] on jars of a few made-up versions: what is shared, what must stay, and what is made public to cross
 * a package.
 */
class NodeDedupeTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val prefix = "com/example/host"

    private fun path(loader: String, version: Int, name: String) = "$prefix/$loader/v$version/$name"

    /**
     * One version's host: `Helper` has a package-private method, and `User` calls it. [extra] adds a class that only
     * this version has.
     */
    private fun host(loader: String, version: Int, extra: String? = null): Map<String, ByteArray> {
        val base = "$prefix/$loader/v$version/common"
        val out = LinkedHashMap<String, ByteArray>()
        ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_SUPER, "$base/Helper", null, "java/lang/Object", null)
            visitMethod(0, "work", "()V", null, null).apply { visitCode(); visitInsn(Opcodes.RETURN); visitMaxs(0, 1); visitEnd() }
            visitEnd()
            out["$base/Helper.class"] = toByteArray()
        }
        ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "$base/User", null, "java/lang/Object", null)
            visitMethod(Opcodes.ACC_PUBLIC, "run", "(L$base/Helper;)V", null, null).apply {
                visitCode(); visitVarInsn(Opcodes.ALOAD, 1)
                visitMethodInsn(Opcodes.INVOKEVIRTUAL, "$base/Helper", "work", "()V", false)
                visitInsn(Opcodes.RETURN); visitMaxs(1, 2); visitEnd()
            }
            visitEnd()
            out["$base/User.class"] = toByteArray()
        }
        if (extra != null) {
            ClassWriter(0).apply {
                visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "$base/$extra", null, "java/lang/Object", null)
                visitEnd()
                out["$base/$extra.class"] = toByteArray()
            }
        }
        return out
    }

    private fun jar(vararg hosts: Map<String, ByteArray>, descriptor: String? = null): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zo ->
            for (m in hosts) for ((n, b) in m) { zo.putNextEntry(ZipEntry(n)); zo.write(b); zo.closeEntry() }
            if (descriptor != null) { zo.putNextEntry(ZipEntry("variants.json")); zo.write(descriptor.toByteArray()); zo.closeEntry() }
        }
        return file
    }

    private fun names(f: File): Set<String> = ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.toSet() }

    private fun access(f: File, entry: String): Int =
        ZipFile(f).use { z -> ClassReader(z.getInputStream(z.getEntry(entry)).readBytes()).access }

    @Test
    fun versionsThatCompiledAlikeShareOneCopy() {
        val output = temp.newFile()
        val result = NodeDedupe.run(jar(host("forge", 1201), host("forge", 1211), host("fabric", 1211)), output, prefix)

        // The oldest version's copy stands for the other two
        assertEquals(4, result.dropped)
        assertEquals(setOf(path("forge", 1201, "common/Helper.class"), path("forge", 1201, "common/User.class")), names(output))
    }

    @Test
    fun aClassOnlyOneVersionHasStaysWhereItIs() {
        val output = temp.newFile()
        NodeDedupe.run(jar(host("forge", 1201, "Only1201"), host("forge", 1211)), output, prefix)
        val kept = names(output)

        assertTrue(path("forge", 1201, "common/Only1201.class") in kept)
        assertFalse(path("forge", 1211, "common/Helper.class") in kept)
    }

    @Test
    fun aClassNamedByADescriptorKeepsItsNameAndTheClassItReachesIsMadePublic() {
        val output = temp.newFile()
        NodeDedupe.run(jar(host("forge", 1201), host("forge", 1211),
            descriptor = """{"entry": "com.example.host.forge.v1211.common.User"}"""), output, prefix)

        // User stays at 1211, so it and Helper (now 1201's copy) sit in two packages
        assertTrue(path("forge", 1211, "common/User.class") in names(output))
        assertTrue(access(output, path("forge", 1201, "common/Helper.class")) and Opcodes.ACC_PUBLIC != 0)
    }

    @Test
    fun anUnsoundResultIsReported() {
        val input = jar(host("forge", 1201), host("forge", 1211))
        val output = temp.newFile()
        val result = NodeDedupe.run(input, output, prefix)
        assertTrue(NodeDedupe.verify(input, output, prefix, result.keep).isEmpty())

        // The same jar with Helper taken out: User names a class that is not there
        val broken = temp.newFile()
        ZipOutputStream(broken.outputStream()).use { zo ->
            ZipFile(output).use { z ->
                for (e in z.entries()) if (!e.name.endsWith("Helper.class")) { zo.putNextEntry(ZipEntry(e.name)); zo.write(z.getInputStream(e).readBytes()); zo.closeEntry() }
            }
        }
        assertFalse(NodeDedupe.verify(input, broken, prefix, result.keep).isEmpty())
    }
}
