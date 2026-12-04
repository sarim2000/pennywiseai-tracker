package com.pennywiseai.tracker.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.household.HouseholdPairing
import com.pennywiseai.tracker.data.household.HouseholdSync
import com.pennywiseai.tracker.worker.HouseholdSyncWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.TimeZone

/**
 * Debug-only (never in release builds) household trigger for scripted checks:
 * pairs two emulators through adb with the real pairing codes (the codes are
 * logged, not confirmed by anyone), and drives sync, sharing and leave. Same
 * DUMP guard as the other probes. Results go to logcat under the tag HouseholdProbe.
 *
 *   A: --es cmd invite                       → logs INVITE <code>
 *   B: --es cmd join --es blob <INVITE code> → logs JOIN <code>
 *   A: --es cmd confirm --es blob <JOIN code>   (within 5 minutes of invite)
 *   --es cmd share --es bank <bank> --es last4 <last4> [--es delay NOW|DELAY_15|ASK] [--ez off true]
 *   --es cmd sync | release-all | leave | status
 */
class HouseholdProbeReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun householdSync(): HouseholdSync
        fun householdPairing(): HouseholdPairing
        fun database(): PennyWiseDatabase
    }

    override fun onReceive(context: Context, intent: Intent) {
        val deps = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                run(context, deps, intent)
            } catch (e: Exception) {
                Log.e(TAG, "FAILED ${intent.getStringExtra("cmd")}", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun run(context: Context, deps: Deps, intent: Intent) {
        val sync = deps.householdSync()
        val pairing = deps.householdPairing()
        val dao = deps.database().householdDao()
        when (intent.getStringExtra("cmd")) {
            "invite" -> {
                val inv = pairing.invite().also { openInvite = it }
                Log.i(TAG, "INVITE ${inv.text}")
            }
            "join" -> {
                val joining = pairing.join(intent.getStringExtra("blob")!!)
                pairing.confirm(joining, intent.getStringExtra("name") ?: "B")
                Log.i(TAG, "JOIN ${joining.text} CODE ${joining.code}")
            }
            "confirm" -> {
                val accepted = pairing.accept(openInvite!!, intent.getStringExtra("blob")!!)
                pairing.confirm(accepted, "Home", TimeZone.getDefault().id, intent.getStringExtra("name") ?: "A")
                openInvite = null
                Log.i(TAG, "CONFIRMED ${accepted.invitation.invite.householdId} CODE ${accepted.code}")
            }
            "share" -> {
                val delay = HouseholdShareDelay.valueOf(intent.getStringExtra("delay") ?: "NOW")
                sync.setShare(intent.getStringExtra("bank").orEmpty(), intent.getStringExtra("last4").orEmpty(), !intent.getBooleanExtra("off", false), delay)
                Log.i(TAG, "SHARE ok")
            }
            "release-all" -> {
                val hh = dao.household() ?: return
                dao.outbox(hh.id).filter { it.notBefore == null }.forEach { sync.release(it.recordUid) }
                Log.i(TAG, "RELEASED")
            }
            "sync" -> HouseholdSyncWorker.syncNow(context)
            "leave" -> sync.leave().also { Log.i(TAG, "LEFT locally") }
            "status" -> {
                val hh = dao.household() ?: return Log.i(TAG, "STATUS none").let { }
                val members = dao.members(hh.id)
                val entries = dao.entries(hh.id)
                Log.i(
                    TAG,
                    "STATUS named=${hh.name.isNotEmpty()} tz=${hh.timeZone} epoch=${hh.epoch} stopped=${hh.syncStopped} cursor=${hh.mailboxCursor} members=${members.size} " +
                        "left=${members.count { it.leftAt != null }} mine=${entries.count { it.authorMemberUid == hh.myMemberUid && !it.tombstone }} " +
                        "partner=${entries.count { it.authorMemberUid != hh.myMemberUid && !it.tombstone }} tombstones=${entries.count { it.tombstone }} " +
                        "outbox=${dao.outbox(hh.id).size} log=${dao.log(hh.id).size} catchup=${hh.catchupRequestId != null} " +
                        "lastSent=${hh.lastSentAt} lastReceived=${hh.lastReceivedAt}"
                )
            }
        }
    }

    private companion object {
        const val TAG = "HouseholdProbe"

        /** A's open invite between the invite and confirm commands (this process only). */
        var openInvite: HouseholdPairing.Invitation? = null
    }
}
