package com.pennywiseai.tracker.di

import com.pennywiseai.tracker.data.receipt.ReceiptTextRecognizer
import com.pennywiseai.tracker.data.receipt.TesseractReceiptTextRecognizer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Binds on-device Tesseract receipt OCR for both standard and F-Droid flavors. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReceiptOcrModule {

    @Binds
    abstract fun bindReceiptTextRecognizer(impl: TesseractReceiptTextRecognizer): ReceiptTextRecognizer
}
