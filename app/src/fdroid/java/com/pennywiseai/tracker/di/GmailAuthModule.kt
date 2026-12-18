package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.data.email.GmailAuth
import com.pennywiseai.tracker.data.email.GmailAuthResult
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

// ponytail: no Gmail on F-Droid; Google's authorization needs Play services. Add an
// AppAuth (browser OAuth) implementation here if F-Droid users ask for it.
class NoGmailAuth @Inject constructor() : GmailAuth {
    override val isAvailable = false
    override suspend fun authorize() = GmailAuthResult.Unavailable
    override suspend fun forget(token: String) = Unit
}

@Module
@InstallIn(SingletonComponent::class)
abstract class GmailAuthModule {
    @Binds
    abstract fun bindGmailAuth(impl: NoGmailAuth): GmailAuth
}
