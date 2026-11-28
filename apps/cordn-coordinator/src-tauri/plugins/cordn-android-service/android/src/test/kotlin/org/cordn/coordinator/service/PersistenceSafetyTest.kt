package org.cordn.coordinator.service

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PersistenceSafetyTest {
    private lateinit var root: File
    @Before fun setUp() { root = Files.createTempDirectory("cordn-persistence").toFile(); InstanceRegistry.ensure(root) }
    @After fun tearDown() { root.deleteRecursively() }

    @Test fun savedStopWinsAndStaleFailureCannotBlockLaterStart() {
        CoordinationLocks.control(root, "default") {
            ReliabilitySettings.setWanted(root, "default", true)
            val first = ReliabilitySettings.generation(root, "default")
            ReliabilitySettings.setWanted(root, "default", false)
            assertFalse(ReliabilitySettings.wanted(root, "default"))
            ReliabilitySettings.setWanted(root, "default", true)
            ReliabilitySettings.blockIfGeneration(root, "default", first)
            assertTrue(ReliabilitySettings.wanted(root, "default"))
            val latest = ReliabilitySettings.generation(root, "default")
            ReliabilitySettings.blockIfGeneration(root, "default", latest)
            assertFalse(ReliabilitySettings.wanted(root, "default"))
            ReliabilitySettings.setWanted(root, "default", true)
            assertTrue(ReliabilitySettings.wanted(root, "default"))
        }
    }
    @Test fun invalidDesiredStateNeverDefaultsToRunning() {
        val f = File(InstanceRegistry.instanceDir(root, "default"), "desired-running.json")
        f.writeText("{broken")
        try { ReliabilitySettings.wanted(root, "default"); fail("corrupt state must fail closed") }
        catch (_: org.json.JSONException) { assertEquals("{broken", f.readText()) }
    }
    @Test fun corruptedRegistryIsNotReplaced() {
        val file = InstanceRegistry.instancesFile(root); file.writeText("not-json")
        try { InstanceRegistry.ensure(root); fail("corrupt registry must fail closed") }
        catch (_: IllegalStateException) { assertEquals("not-json", file.readText()) }
    }
    @Test fun migrationPreservesLegacyCopiesAndRecoversOnRestart() {
        root.deleteRecursively(); root.mkdirs()
        val identity = File(root, "cordn-identity.json"); identity.writeText("encrypted-placeholder")
        val db = File(root, "cordn.sqlite"); db.writeBytes(byteArrayOf(1, 2, 3, 4))
        val result = InstanceRegistry.ensure(root); assertEquals(1, result.length())
        assertEquals(identity.readText(), File(InstanceRegistry.instanceDir(root, "default"), identity.name).readText())
        assertArrayEquals(db.readBytes(), File(InstanceRegistry.instanceDir(root, "default"), db.name).readBytes())
        assertTrue(identity.exists()); assertTrue(db.exists())
        assertEquals(1, InstanceRegistry.ensure(root).length())
    }
    @Test fun interruptedMigrationMismatchNeverDeletesOriginal() {
        root.deleteRecursively(); root.mkdirs()
        val identity = File(root, "cordn-identity.json"); identity.writeText("original")
        val dir = InstanceRegistry.instanceDir(root, "default"); dir.mkdirs()
        File(dir, identity.name).writeText("different")
        try { InstanceRegistry.ensure(root); fail("mismatch must fail") }
        catch (_: IllegalStateException) { assertEquals("original", identity.readText()); assertFalse(InstanceRegistry.instancesFile(root).exists()) }
    }
    @Test fun journalIsBoundedAndRejectsArbitraryText() {
        val dir = InstanceRegistry.instanceDir(root, "default")
        repeat(130) { RecoveryJournal.record(dir, "start") }
        val file = File(dir, "recovery-events.log")
        assertEquals(100, file.readLines().size)
        assertTrue(file.length() < 64 * 1024)
        try { RecoveryJournal.record(dir, "private secret"); fail("arbitrary text must be rejected") }
        catch (_: IllegalArgumentException) { assertFalse(file.readText().contains("private secret")) }
        RecoveryJournal.clear(dir)
        assertFalse(file.exists())
        RecoveryJournal.record(dir, "stop")
        assertEquals(1, file.readLines().size)
    }
    @Test fun missingRegistryWithExistingInstanceDataFailsClosed() {
        File(InstanceRegistry.instanceDir(root, "default"), "cordn.sqlite").writeText("existing data")
        assertTrue(InstanceRegistry.instancesFile(root).delete())
        try { InstanceRegistry.ensure(root); fail("must not silently create registry over existing data") }
        catch (_: IllegalStateException) {
            assertFalse(InstanceRegistry.instancesFile(root).exists())
            assertEquals("existing data", File(InstanceRegistry.instanceDir(root, "default"), "cordn.sqlite").readText())
        }
    }
    @Test fun corruptIdentityIsPreservedAndNotRegenerated() {
        val dir = InstanceRegistry.instanceDir(root, "default")
        val identity = File(dir, "cordn-identity.json"); identity.writeText("{corrupt identity")
        val store = IdentityStore(org.robolectric.RuntimeEnvironment.getApplication(), dir)
        try { store.getOrCreate(null); fail("corrupt identity must fail closed") }
        catch (e: IllegalStateException) { assertTrue(e.message!!.contains("preserved")); assertEquals("{corrupt identity", identity.readText()) }
    }
    @Test fun absentIdentityWithExistingDatabaseNeverCreatesAnotherIdentity() {
        val dir = InstanceRegistry.instanceDir(root, "default")
        val db = File(dir, "cordn.sqlite"); db.writeText("existing database")
        val store = IdentityStore(org.robolectric.RuntimeEnvironment.getApplication(), dir)
        try { store.getOrCreate(null); fail("missing identity with database must fail closed") }
        catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("not replaced")); assertEquals("existing database", db.readText())
            assertFalse(File(dir, "cordn-identity.json").exists())
        }
    }
    @Test fun unreadableKeystoreDoesNotReplaceStoredIdentity() {
        val dir = InstanceRegistry.instanceDir(root, "default")
        val identity = File(dir, "cordn-identity.json")
        val data = """{"ciphertext":"AA==","iv":"AAAAAAAAAAAAAAAA"}"""
        identity.writeText(data)
        try { IdentityStore(org.robolectric.RuntimeEnvironment.getApplication(), dir).getOrCreate(null); fail("unavailable key must not create identity") }
        catch (_: Exception) { assertEquals(data, identity.readText()) }
    }
    @Test fun desiredStateRecoversAtomicBackupAfterInterruptedWrite() {
        CoordinationLocks.control(root, "default") { ReliabilitySettings.setWanted(root, "default", true) }
        val f = File(InstanceRegistry.instanceDir(root, "default"), "desired-running.json")
        val backup = File(f.path + ".bak"); assertTrue(f.renameTo(backup)); f.writeText("{interrupted")
        assertTrue(ReliabilitySettings.wanted(root, "default"))
        assertFalse(backup.exists()); assertTrue(f.readText().contains("true"))
    }
}
