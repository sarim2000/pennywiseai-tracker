package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.data.household.HouseholdWork
import com.pennywiseai.tracker.worker.WorkManagerHouseholdWork
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class HouseholdModule {
    @Binds
    abstract fun bindHouseholdWork(impl: WorkManagerHouseholdWork): HouseholdWork
}
