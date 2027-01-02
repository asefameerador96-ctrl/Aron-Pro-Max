package com.aktcl.aron.feature.dayclose

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.SyncMetaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** D-SUBMIT-LIVE-01: the open Sales Submit page hears of a sent record and of a connection that came back, and of nothing else. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SubmitFollowTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AronDatabase::class.java).allowMainThreadQueries().build()
    @After fun tearDown() = db.close()

    @Test fun aStoredServerAnswerAndAReturnedConnectionEachReReadThePage() = runBlocking<Unit> {
        var returned = 0; val online = MutableStateFlow(false); val heard = Channel<Unit>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) { submitChanges(db, online.drop(1)) { returned++ }.collect { heard.send(it) } }
        delay(500)
        assertNull("nothing changed yet", withTimeoutOrNull(600) { heard.receive() })
        db.referenceDao().putMeta(SyncMetaEntity("server_totals:2026-10-05", "{}"))
        assertNotNull(withTimeout(5_000) { heard.receive() })
        online.value = true
        assertNotNull(withTimeout(5_000) { heard.receive() }); assertEquals("the server is asked again", 1, returned)
        job.cancel()
    }
}
