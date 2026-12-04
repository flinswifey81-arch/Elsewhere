package com.example.phone

import android.content.Context
import android.util.Log
import com.example.data.PersonaDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Called after the Room Story deletion commits, while its app-data mutation lease is still held. */
internal class PhoneStoryMediaCleanup(context: Context, private val personas: PersonaDao) {
    private val app = context.applicationContext

    suspend fun afterStoryDeleted(chatId: String) = withContext(Dispatchers.IO + NonCancellable) {
        // Another Story or a Persona-wide asset can still own independent copies. Never use
        // title, current participant list, or bytes to infer scope, and do not touch Campaign texts.
        cleanup("Gallery copies") {
            val gallery = PhoneGalleryStore(app)
            val owners = personas.getAllPersonaIdsIncludingArchived()
                .mapTo(mutableSetOf()) { gallery.ownerFor(StoryPhoneActions.Target(chatId, it)) }
            gallery.removeArchiveOwners(owners)
        }
        cleanup("conversation appearance") { PhoneContactMediaStore(app).removeStory(chatId) }
        cleanup("attachment drafts") { PhoneAttachmentDrafts(app).removeStory(chatId) }
        cleanup("group drafts") { PhoneGroupDraftStore(app).removeStory(chatId) }
        cleanup("group history") {
            com.example.phonelab.systems.PhoneStore(app).use { if (it.existsOnDisk()) it.groups.deleteStory(chatId) }
        }
        cleanup("organizer") { PhoneOrganizerStore(app).deleteStory(chatId) }
        cleanup("notifications") { PhoneNotificationState(app).deleteStory(chatId) }
        cleanup("standalone music") { PhoneMusicStore(app).removeStandaloneStory(chatId) }
    }

    private suspend fun cleanup(kind: String, action: suspend () -> Unit) {
        try { action() }
        catch (_: Exception) {
            // The Story was already deleted. Keep independent stores untouched rather than
            // risk a broad delete; this is a cleanup error, not a failed Story deletion.
            Log.w("PhoneStoryMediaCleanup", "Could not complete deleted Story cleanup: $kind.")
        }
    }
}
