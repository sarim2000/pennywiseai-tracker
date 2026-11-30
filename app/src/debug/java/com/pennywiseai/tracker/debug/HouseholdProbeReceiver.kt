package com.pennywiseai.tracker.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.household.Envelope
import com.pennywiseai.tracker.data.household.HouseholdCrypto
import com.pennywiseai.tracker.data.household.HouseholdMailbox
import com.pennywiseai.tracker.data.household.HouseholdSync
import com.pennywiseai.tracker.data.household.LogEntry
import com.pennywiseai.tracker.data.household.LogSignature
import com.pennywiseai.tracker.data.household.MembershipState
import com.pennywiseai.tracker.data.household.SignedLogEntry
import com.pennywiseai.tracker.data.household.b64
import com.pennywiseai.tracker.data.household.unb64
import com.pennywiseai.tracker.worker.HouseholdSyncWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.TimeZone
import java.util.UUID

/**
 * Debug-only (never in release builds) household trigger until the pairing UI
 * lands: pairs two emulators through adb instead of QR codes, and drives sync,
 * sharing and leave. Same DUMP guard as the other probes. Results go to logcat
 * under the tag HouseholdProbe.
 *
 *   A: --es cmd invite                       → logs INVITE <blob>
 *   B: --es cmd join --es blob <INVITE blob> → logs JOIN <blob>
 *   A: --es cmd confirm --es blob <JOIN blob>
 *   --es cmd share --es bank <bank> --es last4 <last4> [--es delay NOW|DELAY_15|ASK] [--ez off true]
 *   --es cmd sync | release-all | leave | status
 *
 * No 6-digit code and no QR expiry here: the real pairing screen does those.
 */
class HouseholdProbeReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun householdSync(): HouseholdSync
        fun householdMailbox(): HouseholdMailbox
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
        val mailbox = deps.householdMailbox()
        val dao = deps.database().householdDao()
        val keys = sync.keys
        val prefs = context.getSharedPreferences("household_probe", Context.MODE_PRIVATE)
        when (intent.getStringExtra("cmd")) {
            "invite" -> {
                val ch = mailbox.challenge()
                val me = UUID.randomUUID().toString()
                val token = HouseholdMailbox.newToken()
                val issuedAt = System.currentTimeMillis()
                prefs.edit { putString("invite", JSONObject().put("h", ch.householdId).put("c", ch.challenge).put("u", me).put("tok", token).put("t", issuedAt).toString()) }
                val blob = JSONObject().put("h", ch.householdId).put("c", ch.challenge).put("t", issuedAt).put("u", me)
                    .put("s", b64(keys.signingPublic)).put("a", b64(keys.agreementPublic)).put("th", HouseholdMailbox.tokenHash(token))
                Log.i(TAG, "INVITE ${b64(blob.toString().toByteArray())}")
            }
            "join" -> {
                val q = JSONObject(String(unb64(intent.getStringExtra("blob")!!)))
                val hh = q.getString("h")
                val me = UUID.randomUUID().toString()
                val token = HouseholdMailbox.newToken()
                val (_, add) = genesis(hh, q.getLong("t"), q.getString("u"), unb64(q.getString("s")), unb64(q.getString("a")), me, keys.signingPublic, keys.agreementPublic)
                val roster = HouseholdMailbox.roster(
                    hh,
                    q.getString("c"),
                    listOf(HouseholdMailbox.deviceId(unb64(q.getString("s"))) to q.getString("th"), HouseholdMailbox.deviceId(keys.signingPublic) to HouseholdMailbox.tokenHash(token))
                )
                sync.adopt(HouseholdEntity(id = hh, name = "", myMemberUid = me, epoch = 0, timeZone = TimeZone.getDefault().id, createdAt = System.currentTimeMillis()), token, emptyList())
                val blob = JSONObject().put("u", me).put("s", b64(keys.signingPublic)).put("a", b64(keys.agreementPublic))
                    .put("th", HouseholdMailbox.tokenHash(token)).put("e1", b64(add.sign(me, 1, keys).der)).put("r", b64(keys.sign(roster)))
                Log.i(TAG, "JOIN ${b64(blob.toString().toByteArray())}")
            }
            "confirm" -> {
                val inv = JSONObject(prefs.getString("invite", null)!!)
                val q = JSONObject(String(unb64(intent.getStringExtra("blob")!!)))
                val hh = inv.getString("h")
                val me = inv.getString("u")
                val token = inv.getString("tok")
                val bSign = unb64(q.getString("s"))
                val (create, add) = genesis(hh, inv.getLong("t"), me, keys.signingPublic, keys.agreementPublic, q.getString("u"), bSign, unb64(q.getString("a")))
                val e0 = SignedLogEntry.of(create, create.sign(me, 1, keys))
                val e1 = SignedLogEntry.of(add, add.sign(me, 0, keys), LogSignature(q.getString("u"), 1, unb64(q.getString("e1"))))
                val state = MembershipState(hh).apply(e0).apply(e1)
                val epoch = state.nextEpoch(System.currentTimeMillis()).first
                val e2 = SignedLogEntry.of(epoch, epoch.sign(me, 0, keys))
                val devices = listOf(HouseholdMailbox.deviceId(keys.signingPublic) to HouseholdMailbox.tokenHash(token), HouseholdMailbox.deviceId(bSign) to q.getString("th"))
                val roster = HouseholdMailbox.roster(hh, inv.getString("c"), devices)
                mailbox.create(
                    hh,
                    inv.getString("c"),
                    listOf(
                        HouseholdMailbox.Device(b64(HouseholdMailbox.spki(keys.signingPublic)), devices[0].second, b64(keys.sign(roster))),
                        HouseholdMailbox.Device(b64(HouseholdMailbox.spki(bSign)), devices[1].second, q.getString("r"))
                    )
                )
                val genesis = listOf(e0, e1, e2)
                mailbox.put(hh, token, 1, Envelope.log(hh, 0, me, keys, genesis).encode())
                sync.adopt(HouseholdEntity(id = hh, name = "", myMemberUid = me, epoch = 0, timeZone = TimeZone.getDefault().id, createdAt = System.currentTimeMillis()), token, genesis)
                prefs.edit { remove("invite") }
                Log.i(TAG, "CONFIRMED $hh")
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
                    "STATUS epoch=${hh.epoch} stopped=${hh.syncStopped} cursor=${hh.mailboxCursor} members=${members.size} " +
                        "left=${members.count { it.leftAt != null }} mine=${entries.count { it.authorMemberUid == hh.myMemberUid && !it.tombstone }} " +
                        "partner=${entries.count { it.authorMemberUid != hh.myMemberUid && !it.tombstone }} tombstones=${entries.count { it.tombstone }} " +
                        "outbox=${dao.outbox(hh.id).size} log=${dao.log(hh.id).size} catchup=${hh.catchupRequestId != null} " +
                        "lastSent=${hh.lastSentAt} lastReceived=${hh.lastReceivedAt}"
                )
                entries.forEach { Log.i(TAG, "ENTRY ${it.authorMemberUid.take(8)} rev=${it.revision} tomb=${it.tombstone} ${it.amount.toPlainString()} ${it.currency} ${it.merchant}") }
            }
        }
    }

    /** Genesis entries 0 and 1, which both phones compute from the invite alone. */
    private fun genesis(hh: String, at: Long, a: String, aSign: ByteArray, aAgree: ByteArray, b: String, bSign: ByteArray, bAgree: ByteArray) =
        MembershipState(hh).next(HouseholdMembershipKind.CREATE, a, at, aSign, aAgree).let { create ->
            // ADD's frame depends only on CREATE's body, so it can be built before anyone signed CREATE.
            create to LogEntry(hh, 1, HouseholdCrypto.sha256(create.body), HouseholdMembershipKind.ADD, b, bSign, bAgree, epoch = 0, createdAt = at)
        }

    private companion object {
        const val TAG = "HouseholdProbe"
    }
}
