// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.Manifest
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupPlace
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.FoundBackup
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.core.MAIN_DEVICE
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.backupPlan
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isMain
import com.serigalan.sotto.core.set
import com.serigalan.sotto.device.ChosenFolder
import com.serigalan.sotto.device.CodeScanner
import com.serigalan.sotto.device.Look
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import java.io.File
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Backups and the devices of the account, as a finger uses them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupTest : WholeApp() {
    @get:Rule val temporary = TemporaryFolder()
    private val test get() = parts as TestParts

    private fun <T> read(block: SottoDb.() -> T): T = runBlocking { parts.store.read(block) }
    private fun write(block: SottoDb.() -> Unit) = runBlocking { parts.store.write(block) }
    private fun plan(place: BackupPlace) = read { backupPlan(place, ZoneId.systemDefault()) }

    private fun settings(vararg way: String) {
        waitFor("Ada Lovelace")
        tapOn("Einstellungen")
        waitFor("Privatsphäre")
        for (step in way) {
            if (step == "Backups") turn()
            tap(step)
        }
    }

    /** What the picker for folders answers to the app. */
    private fun choose(folder: File) {
        val uri = TestDocuments.offer(folder)
        rule.waitForIdle()
        rule.runOnUiThread { shadowOf(rule.activity).run { receiveResult(nextStartedActivityForResult.intent, Activity.RESULT_OK, TestDocuments.answer(uri)) } }
    }

    private fun toggle() {
        rule.waitUntilAtLeastOneExists(isToggleable(), LONG)
        rule.onNode(isToggleable()).performClick()
    }

    @Test fun backupsOnThePhoneAreTurnedOnAndWritten() {
        settings("Backups", "Lokale Backups")
        waitFor("Backup")
        toggle()
        choose(temporary.newFolder())
        waitFor("Documents")
        waitFor("Wöchentlich, in Kürze")
        waitFor("Noch keins")
        shot("k1-local")
        tap("Backup erstellen")
        until { plan(BackupPlace.FOLDER).lastAt > 0 }
        waitFor("3,2 MB")
        assertEquals("write 2 into", test.kept.asked.single().substringBeforeLast(' '))
        tap("Aufbewahren")
        waitFor("5 Backups")
        tap("5 Backups")
        until { plan(BackupPlace.FOLDER).keep == 5 }
        tapOn("Zurück")
        tap("Häufigkeit")
        tap("Täglich")
        tapOn("Zurück")
        waitFor("Täglich, ab")
        test.kept.result = BackupResult.Not(BackupTrouble.NO_FOLDER)
        tap("Backup erstellen")
        until { plan(BackupPlace.FOLDER).trouble != null }
        waitFor("5 Backups")
        rule.waitUntilAtLeastOneExists(hasText("Ordner nicht verfügbar"), LONG)
        shot("k2-trouble")
    }

    @Test fun theBackupWithSignalIsOnlyForTheMainDevice() {
        settings("Backups")
        waitFor("Nur auf dem Hauptgerät")
        write { this[Account.DEVICE] = MAIN_DEVICE }
        rule.waitUntilDoesNotExist(hasText("Nur auf dem Hauptgerät"), LONG)
        tap("Cloud-Backups")
        waitFor("Backup")
        toggle()
        waitFor("Schlüssel notiert?")
        tap("Einschalten")
        waitFor("Täglich, in Kürze")
        tap("Backup erstellen")
        until { "write to the cloud" in test.kept.asked }
        test.kept.deletes = BackupTrouble.OFFLINE
        toggle()
        tap("Löschen")
        waitFor("Keine Verbindung zu Signal")
        assertTrue(plan(BackupPlace.CLOUD).on)
        test.kept.deletes = null
        toggle()
        tap("Löschen")
        until { !plan(BackupPlace.CLOUD).on }
    }

    @Test fun aBackupIsRestoredWithItsKey() {
        settings("Backups", "Backup wiederherstellen")
        val folder = temporary.newFolder()
        waitFor("Aus einem Ordner")
        tap("Aus einem Ordner")
        choose(folder)
        waitFor("In diesem Ordner ist kein Backup")
        tapOn("Zurück")
        val inside = ChosenFolder.of(rule.activity, TestDocuments.offer(folder).toString())!!
        test.kept.found = listOf(FoundBackup(1_766_200_000_000, inside, null), FoundBackup(1_765_600_000_000, inside, null))
        tap("Aus einem Ordner")
        choose(folder)
        waitFor("Backup wählen")
        shot("k3-found")
        rule.onAllNodesWithText("Dez.", substring = true)[0].performClick()
        // The key of this account does not open it.
        waitFor("Gib den Schlüssel dieses Backups ein")
        type("b".repeat(64))
        tap("Wiederherstellen")
        waitFor("Dieser Schlüssel öffnet das Backup nicht")
        shot("k4-wrong-key")
        retype("AAAA ".repeat(16))
        retype("aaaa ".repeat(16))
        waitFor("64 von 64 Zeichen")
        tap("Wiederherstellen")
        waitFor("Wiederhergestellt: 1.234 Nachrichten, 56 Dateien")
        shot("k5-restored")
        tap("Fertig")
        waitFor("Lesekreis")
    }

    @Test fun theKeyIsShownWhenItIsAskedFor() {
        settings("Backups", "Schlüssel anzeigen")
        waitFor("Sotto kennt den Schlüssel dieses Kontos nicht")
        write { this[Account.POOL] = "abcd".repeat(16) }
        waitFor("Bewahre ihn sicher auf")
        tap("Schlüssel anzeigen")
        rule.waitUntilNodeCount(hasText("abcd"), 16, LONG)
    }

    @Test fun thePhoneBecomesTheMainDevice() {
        settings("Konto", "Als Hauptgerät festlegen")
        test.devices.answer = MainResult.NEEDS_CODE
        tap("Festlegen")
        waitFor("Dein Konto verlangt den Einmalcode")
        type("111111")
        tap("Festlegen")
        waitFor("Dieser Code stimmt nicht")
        retype("123456")
        tap("Festlegen")
        until { read { isMain } }
        waitFor("Sotto ist jetzt das Hauptgerät")
        waitFor("Gekoppelte Geräte")
    }

    @Test fun otherDevicesComeAndGo() {
        shadowOf(rule.activity.application as App).grantPermissions(Manifest.permission.CAMERA)
        write { this[Account.DEVICE] = MAIN_DEVICE }
        settings("Konto", "Gekoppelte Geräte")
        waitFor("Signal Desktop")
        waitFor("Unbenanntes Gerät")
        shot("k6-devices")
        tap("Signal Desktop")
        waitFor("Signal Desktop entkoppeln?")
        tap("Entkoppeln")
        rule.waitUntilDoesNotExist(hasText("Signal Desktop"), LONG)
        tap("Neues Gerät koppeln")
        waitFor("Halte die Kamera auf den Code")
        until { test.seen.subscriptionCount.value > 0 }
        test.seen.tryEmit(Look.Picture(Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }))
        test.seen.tryEmit(Look.Code("https://example.org"))
        waitFor("Das ist kein Code zum Koppeln eines Geräts.")
        test.seen.tryEmit(Look.Code("sgnl://linkdevice?old"))
        waitFor("Verlauf übertragen")
        rule.onNodeWithText("Koppeln").performClick()
        waitFor("Der Code ist abgelaufen")
        tapOn("Zurück")
        tap("Neues Gerät koppeln")
        until { test.seen.subscriptionCount.value > 0 }
        test.seen.tryEmit(Look.Code("sgnl://linkdevice?uuid=x"))
        waitFor("Verlauf übertragen")
        shot("k7-link")
        rule.onNodeWithText("Koppeln").performClick()
        waitFor("Tablet")
        // The history of this one would take long, and is not waited for.
        tap("Neues Gerät koppeln")
        until { test.seen.subscriptionCount.value > 0 }
        test.seen.tryEmit(Look.Code("sgnl://linkdevice?slow"))
        waitFor("Verlauf übertragen")
        rule.onNodeWithText("Koppeln").performClick()
        waitFor("Fotos und Dateien: 12 von 340")
        shot("k8-linking")
        // The word about the one before covers the button for a while.
        rule.waitUntilDoesNotExist(hasText("Gerät gekoppelt"), LONG)
        tap("Abbrechen")
        waitFor("Das Gerät ist gekoppelt, aber der Verlauf")
        waitFor("Laptop")
    }

    @Test fun theHistoryIsFetchedByLinkingOnceMore() {
        settings("Konto")
        waitFor("Koppelung aufheben")
        shot("k9-account")
        tap("Verlauf übertragen")
        until { test.steps.subscriptionCount.value > 0 }
        test.steps.tryEmit(LinkStep.Code("sgnl://linkdevice?uuid=x"))
        waitFor("Gekoppelte Geräte")
        shot("k9-link-again")
        test.steps.tryEmit(LinkStep.Registering)
        waitFor("Dieses Telefon wird")
        test.steps.tryEmit(LinkStep.Linked)
        waitFor("Darf Sotto verbunden bleiben")
        tap("Später")
        waitFor("Lesekreis")
    }

    private fun see(code: String) {
        until { test.seen.subscriptionCount.value > 0 }
        test.seen.tryEmit(Look.Code(code))
    }

    @Test fun codesAreScannedToCompareAndToFind() {
        shadowOf(rule.activity.application as App).grantPermissions(Manifest.permission.CAMERA)
        waitFor("Ada Lovelace")
        write { keysQueries.putIdentity(Owner.ACI, TestApp.ADA, ByteArray(33) { 5 }, 1, true) }
        tap("Ada Lovelace")
        waitFor("Neue Nachrichten")
        tapOn("Details")
        tap("Sicherheitsnummer")
        tap("Code zum Vergleichen")
        tap("Scannen")
        waitFor("Halte die Kamera")
        see("whatever it says")
        waitFor("Die Nummern stimmen überein")
        waitFor("Verifiziert")
        until { read { personQueries.byAci(TestApp.ADA).executeAsOne().verified } }
        // As long as it is there, the notice covers the last row of every page.
        rule.waitUntilDoesNotExist(hasText("Die Nummern stimmen überein"), LONG)
        repeat(3) { tapOn("Zurück"); rule.waitForIdle() }
        waitFor("Lesekreis")
        tapOn("Erstellen")
        tap("Code scannen")
        waitFor("Halte die Kamera")
        see("https://example.org")
        waitFor("Das ist kein Code von Signal.")
        see("https://signal.group/#chor")
        waitFor("Wir singen dienstags.")
    }

    /** With the real thing behind it: Signal's format in a folder that is only reached through another app. */
    @Test fun aRealBackupGoesThroughAndroidsFolders() {
        waitFor("Ada Lovelace")
        val folder = temporary.newFolder()
        val chosen = ChosenFolder.of(rule.activity, TestDocuments.offer(folder).toString())!!
        assertEquals("Documents", ChosenFolder.nameOf(TestDocuments.offer(folder).toString()))
        write {
            this[Account.POOL] = "uwtx6m3kf90zq2h8r5bn7c1jvd4lae0pys3guwtx6m3kf90zq2h8r5bn7c1jvd4l"
            this[Account.PROFILE_KEY] = com.serigalan.sotto.core.Bytes(ByteArray(32) { 1 })
        }
        val real = parts.signal.folderBackups
        runBlocking {
            assertTrue(real.write(chosen, 1) is BackupResult.Done)
            assertTrue(real.write(chosen, 1) is BackupResult.Done)
            val found = real.find(chosen)
            assertTrue(found.isNotEmpty())
            // The group of the test has a made-up name, so it comes in once more under the right one.
            assertEquals(RestoreResult.Done(3, 0), real.read(found.first(), null) {})
            assertEquals(RestoreResult.Done(0, 0), real.read(found.first(), null) {})
            parts.store.write { messageQueries.clear(chatQueries.byPerson(personQueries.byAci(TestApp.ADA).executeAsOne().id).executeAsOne().id) }
            assertEquals(RestoreResult.Done(2, 0), real.read(found.first(), null) {})
        }
        assertEquals(setOf(".nomedia", "files"), File(folder, "SignalBackups").list()!!.filter { !it.startsWith("signal-backup-") }.toSet())
        folder.deleteRecursively()
        assertNull(ChosenFolder.of(rule.activity, "content://nobody/tree/x"))
        try {
            chosen.list()
            throw AssertionError("a folder that is gone")
        } catch (_: IOException) {
        }
    }

    @Test fun aCodeIsReadFromAPicture() {
        fun picture(text: String, turned: Float): Bitmap {
            val code = Encoder.encode(text, ErrorCorrectionLevel.L).matrix
            val bitmap = Bitmap.createBitmap(900, 700, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap).apply { drawColor(Color.LTGRAY); rotate(turned, 450f, 350f) }
            val paint = Paint().apply { color = Color.WHITE }
            canvas.drawRect(200f, 100f, 700f, 600f, paint)
            paint.color = Color.DKGRAY
            val step = 400f / code.width
            for (y in 0 until code.height) for (x in 0 until code.width) if (code.get(x, y).toInt() == 1) canvas.drawRect(250 + x * step, 150 + y * step, 250 + (x + 1) * step, 150 + (y + 1) * step, paint)
            return bitmap
        }
        val url = "sgnl://linkdevice?uuid=ZmFrZS11dWlkLWZvci1hLXBpY3R1cmU%3D&pub_key=BWFzZGZhc2RmYXNkZmFzZGZhc2RmYXNkZmFzZGZhc2Rm&capabilities=backup5"
        for (turned in listOf(0f, 12f, 90f)) assertEquals(url, CodeScanner.read(picture(url, turned)))
        assertNull(CodeScanner.read(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
    }
}
