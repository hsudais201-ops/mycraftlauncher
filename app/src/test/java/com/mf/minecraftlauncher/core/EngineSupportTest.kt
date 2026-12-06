package com.mf.minecraftlauncher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSupportTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val linux = RuleContext(osNames = setOf("linux"), osArch = "aarch64")

    private fun lib(name: String, rules: String = ""): String {
        val path = MavenName.parse(name)!!.relativePath()
        return """{"name":"$name",$rules"downloads":{"artifact":{"path":"$path","sha1":"$sha","size":10,"url":"https://libraries.minecraft.net/$path"}}}"""
    }

    private fun version(vararg libraries: String): VersionMetadata =
        VersionParser.parse(parseJsonObject("""{"id":"t1","mainClass":"m","libraries":[${libraries.joinToString(",")}]}"""))

    @Test fun glfwGamesAreFine() {
        val v = version(lib("org.lwjgl:lwjgl:3.3.3"), lib("org.lwjgl:lwjgl-glfw:3.3.3"))
        assertNull(EngineSupport.problem(v, linux))
    }

    @Test fun gamesWithoutAnyLwjgl3WindowLibraryAreFine() {
        assertNull(EngineSupport.problem(version(lib("org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209")), linux))
        assertNull(EngineSupport.problem(version(), linux))
    }

    @Test fun sdlOnlyGamesAreRefusedWithAReason() {
        val v = version(lib("org.lwjgl:lwjgl:3.4.3"), lib("org.lwjgl:lwjgl-sdl:3.4.3"),
            lib("org.lwjgl:lwjgl-sdl:3.4.3:natives-linux"))
        val reason = EngineSupport.problem(v, linux)
        assertNotNull(reason)
        assertTrue(reason, reason!!.contains("SDL"))
        assertTrue(reason, reason.contains("t1"))
    }

    @Test fun aGameThatBringsBothWindowLibrariesIsLeftToRun() {
        val v = version(lib("org.lwjgl:lwjgl-sdl:3.4.3"), lib("org.lwjgl:lwjgl-glfw:3.4.3"))
        assertNull(EngineSupport.problem(v, linux))
    }

    @Test fun aLibraryThatTheRulesTurnOffForThisPhoneDoesNotCount() {
        val windowsOnly = """"rules":[{"action":"allow","os":{"name":"windows"}}],"""
        val v = version(lib("org.lwjgl:lwjgl-sdl:3.4.3", windowsOnly))
        assertNull(EngineSupport.problem(v, linux))
        val onLinux = """"rules":[{"action":"allow","os":{"name":"linux"}}],"""
        assertEquals(false, EngineSupport.problem(version(lib("org.lwjgl:lwjgl-sdl:3.4.3", onLinux)), linux) == null)
    }
}
