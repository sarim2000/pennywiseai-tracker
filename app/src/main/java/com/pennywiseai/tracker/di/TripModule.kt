package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.data.trip.TripNudges
import com.pennywiseai.tracker.worker.TripNudgeChecker
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class TripModule {

    @Binds
    abstract fun bindTripNudges(impl: TripNudgeChecker): TripNudges
}
