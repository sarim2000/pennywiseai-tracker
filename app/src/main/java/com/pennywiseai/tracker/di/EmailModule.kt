package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.email.security.AndroidKeyStoreEmailKeyProvider
import com.pennywiseai.tracker.email.security.EmailSecretKeyProvider
import com.pennywiseai.tracker.email.sync.EmailIngestionSink
import com.pennywiseai.tracker.email.sync.EmailTransactionIngestionSink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class EmailModule {

    @Binds
    @Singleton
    abstract fun bindEmailSecretKeyProvider(
        impl: AndroidKeyStoreEmailKeyProvider
    ): EmailSecretKeyProvider

    @Binds
    @Singleton
    abstract fun bindEmailIngestionSink(
        impl: EmailTransactionIngestionSink
    ): EmailIngestionSink
}
