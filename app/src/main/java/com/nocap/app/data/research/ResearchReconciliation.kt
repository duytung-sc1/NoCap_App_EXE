package com.nocap.app.data.research

import java.util.UUID

/** A remote record cannot replace an unacknowledged local operation. */
internal fun shouldApplyResearchChange(hasPending: Boolean, localVersion: Long, remoteVersion: Long): Boolean =
    !hasPending && remoteVersion > localVersion

/** Only an operation never sent before can be blocked based on a deleted parent.
 * An attempted operation must be retried unchanged for idempotent receipt. */
internal fun shouldBlockOrphanMembership(attempted: Boolean, deletedParent: Boolean): Boolean =
    !attempted && deletedParent

/** Identical to the existing Web/Android sync identity for a highlight. */
internal fun researchHighlightRemoteId(annotationId: String): String {
    val key=annotationId.toByteArray(Charsets.UTF_8).joinToString("") { "%02X".format(it) }
    return UUID.nameUUIDFromBytes("nocap-sync-v1:highlights:$key".toByteArray(Charsets.UTF_8)).toString()
}

internal fun shouldDeferMissingAnnotation(attempted: Boolean, availableLocally: Boolean, deletedRemotely: Boolean): Boolean =
    !attempted && (!availableLocally || deletedRemotely)
