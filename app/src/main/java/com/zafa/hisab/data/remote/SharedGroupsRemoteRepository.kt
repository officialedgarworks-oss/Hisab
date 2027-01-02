package com.zafa.hisab.data.remote

import android.content.Context
import com.zafa.hisab.data.local.SharedGroupAdjustmentEntity
import com.zafa.hisab.data.local.SharedGroupEntity
import com.zafa.hisab.data.local.SharedGroupExpenseEntity
import com.zafa.hisab.data.local.SharedGroupSettlementEntity
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

class SharedGroupsRemoteRepository(context: Context? = null) {
    init {
        if (context != null) {
            SupabaseClient.init(context)
        }
    }

    private fun currentUid(): String? = SupabaseClient.currentUser?.uid

    suspend fun pushGroup(group: SharedGroupEntity, memberUids: List<String>): Result<Unit> {
        val uid = currentUid() ?: return Result.success(Unit)
        val effectiveOwner = group.ownerUid.ifBlank { uid }
        val participants = (memberUids + effectiveOwner).filter { it.isNotBlank() }.distinct()
        return try {
            SupabaseClient.restUpsert(
                "shared_groups",
                JSONObject()
                    .put("id", group.id)
                    .put("name", group.name.take(80))
                    .put("currency", group.currency.take(5))
                    .put("owner_uid", effectiveOwner)
                    .put("owner_name", group.ownerName.take(80))
                    .put("is_two_person", group.isTwoPerson)
                    .put("member_uids", JSONArray(participants)),
                onConflict = "id",
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pushExpense(expense: SharedGroupExpenseEntity): Result<Unit> {
        val uid = currentUid() ?: return Result.success(Unit)
        return try {
            SupabaseClient.restUpsert(
                "shared_group_expenses",
                JSONObject()
                    .put("id", expense.id)
                    .put("group_id", expense.groupId)
                    .put("title", expense.title.take(120))
                    .put("paid_by_member_key", expense.paidByMemberKey.take(128))
                    .put("paid_by_name", expense.paidByName.take(80))
                    .put("amount_minor", expense.amountMinor)
                    .put("split_mode", expense.splitMode)
                    .put("shares_json", expense.sharesJson.take(4000))
                    .put("notes", expense.notes.take(500))
                    .put("timestamp_millis", expense.timestampMillis)
                    .put("created_by_uid", expense.createdByUid.ifBlank { uid }),
                onConflict = "id",
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pushSettlement(settlement: SharedGroupSettlementEntity): Result<Unit> {
        val uid = currentUid() ?: return Result.success(Unit)
        return try {
            SupabaseClient.restUpsert(
                "shared_group_settlements",
                JSONObject()
                    .put("id", settlement.id)
                    .put("group_id", settlement.groupId)
                    .put("from_member_key", settlement.fromMemberKey.take(128))
                    .put("from_name", settlement.fromName.take(80))
                    .put("to_member_key", settlement.toMemberKey.take(128))
                    .put("to_name", settlement.toName.take(80))
                    .put("amount_minor", settlement.amountMinor)
                    .put("note", settlement.note.take(300))
                    .put("timestamp_millis", settlement.timestampMillis)
                    .put("recorded_by_uid", settlement.recordedByUid.ifBlank { uid }),
                onConflict = "id",
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pushAdjustment(adjustment: SharedGroupAdjustmentEntity): Result<Unit> {
        val uid = currentUid() ?: return Result.success(Unit)
        return try {
            SupabaseClient.restUpsert(
                "shared_group_adjustments",
                JSONObject()
                    .put("id", adjustment.id)
                    .put("group_id", adjustment.groupId)
                    .put("member_key", adjustment.memberKey.take(128))
                    .put("member_name", adjustment.memberName.take(80))
                    .put("amount_delta_minor", adjustment.amountDeltaMinor)
                    .put("reason", adjustment.reason.take(300))
                    .put("actor_uid", adjustment.actorUid.ifBlank { uid })
                    .put("actor_name", adjustment.actorName.take(80)),
                onConflict = "id",
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
