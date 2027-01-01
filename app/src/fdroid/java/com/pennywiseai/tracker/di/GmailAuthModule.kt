package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.data.email.GmailSource
import com.pennywiseai.tracker.data.email.ImapGmailSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Google's sign-in needs Play services, so this build reads Gmail over IMAP with an app password. */
@Module
@InstallIn(SingletonComponent::class)
abstract class GmailAuthModule {
    @Binds
    abstract fun bindGmailSource(impl: ImapGmailSource): GmailSource
}
