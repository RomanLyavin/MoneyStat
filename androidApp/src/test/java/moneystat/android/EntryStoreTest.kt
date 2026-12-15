package moneystat.android

import moneystat.core.AccrualMode
import moneystat.core.Entry
import moneystat.core.Kind
import moneystat.core.Periodicity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EntryStoreTest {

    private fun tempDir(): File = Files.createTempDirectory("moneystat-store-test").toFile()

    private fun sample() = listOf(
        Entry(
            id = "a", kind = Kind.INCOME, name = "Зарплата", amountCents = 100_000,
            periodicity = Periodicity.MONTHLY, startDate = null, hasPercent = false,
            annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY, endDate = null
        )
    )

    @Test
    fun saveAndLoad_roundTrip_andCreatesBackupOnNextSave() {
        val dir = tempDir()
        try {
            val file = File(dir, "moneystat.json")
            val store = EntryStore(file)
            store.save(sample())
            val first = store.load()
            assertEquals(1, first.rows.size)
            assertEquals("a", first.rows[0].id)

            store.save(sample().map { it.copy(amountCents = 200_000) })
            assertTrue(File(dir, "moneystat.json.bak").exists())
            val second = store.load()
            assertEquals(200_000, second.rows[0].amountCents)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun load_corruptedMain_fallsBackToBackupWithWarning() {
        val dir = tempDir()
        try {
            val file = File(dir, "moneystat.json")
            val store = EntryStore(file)
            store.save(sample())
            store.save(sample().map { it.copy(amountCents = 300_000) })
            file.writeText("{broken json")
            val result = store.load()
            assertNotNull(result.warning)
            assertEquals(1, result.rows.size)
            assertEquals(100_000, result.rows[0].amountCents) // предыдущая сохранённая копия
        } finally {
            dir.deleteRecursively()
        }
    }
}
