package com.riffforge

import com.riffforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.URLClassLoader

/** Each of these starts with none of the app loaded, as at launch, when a saved project may be the first thing read. */
class FirstLoadTest {
    private val path = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }.toTypedArray()
    private fun fresh() = URLClassLoader(path, ClassLoader.getSystemClassLoader().parent)

    @Test fun `a saved project opens first thing`() {
        assertEquals("Compressor 13, Cutoff 700.0, Saw", Class.forName(FirstLoad::class.java.name, true, fresh()).getMethod("read").invoke(null))
    }

    @Test fun `any part of the model may be loaded first`() {
        val dir = File(Track::class.java.protectionDomain.codeSource.location.toURI())
        val names = if (dir.isDirectory) File(dir, "com/riffforge/model").list()!!.toList()
            else java.util.zip.ZipFile(dir).use { z -> z.entries().asSequence().map { it.name }.filter { it.startsWith("com/riffforge/model/") }.map { it.substringAfterLast('/') }.toList() }
        val classes = names.filter { it.endsWith(".class") && '$' !in it }.map { "com.riffforge.model." + it.removeSuffix(".class") }
        assertTrue(classes.size > 40)
        assertEquals(emptyList<String>(), classes.mapNotNull { c -> fresh().use { l -> try { Class.forName(c, true, l); null } catch (e: Throwable) { "$c: ${e.cause ?: e}" } } })
    }
}

object FirstLoad {
    @JvmStatic fun read(): String {
        val saved = """{"tracks":[{"id":1,"slot":0,"name":"x","instrument":"Synth","synth":{"Cutoff":700.0},"effects":[{"type":"Compressor","values":{"0":-20.0}}]}]}"""
        val t = Json.decodeFromString<Project>(saved).tracks[0]
        return "${t.effects[0].type} ${t.effects[0].type.params.size}, ${t.synth.entries.joinToString { "${it.key} ${it.value}" }}, ${SynthParam.Osc1Shape.spec.choices?.get(2)}"
    }
}
