package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.domain.security.DefaultMasterKeyProvider
import com.pennywiseai.tracker.domain.security.MasterKeyProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SecurityModule {

    @Binds
    @Singleton
    abstract fun bindMasterKeyProvider(
        impl: DefaultMasterKeyProvider
    ): MasterKeyProvider
}
