package cz.cartkit.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences

// Queue one-shot decisions behind pending edits. An identity update leaves the file untouched.
internal suspend fun DataStore<Preferences>.committedPreferences(): Preferences = updateData { it }
