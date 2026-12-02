package com.pennywiseai.tracker.ui.icons

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.BakeryDining
import androidx.compose.material.icons.filled.BeachAccess
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.BusinessCenter
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.CurrencyExchange
import androidx.compose.material.icons.filled.DeliveryDining
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Elderly
import androidx.compose.material.icons.filled.EmojiFoodBeverage
import androidx.compose.material.icons.filled.EvStation
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Fastfood
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Hiking
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hotel
import androidx.compose.material.icons.filled.Icecream
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.LocalAtm
import androidx.compose.material.icons.filled.LocalBar
import androidx.compose.material.icons.filled.LocalCafe
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.LocalLaundryService
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.filled.LocalPharmacy
import androidx.compose.material.icons.filled.LocalPizza
import androidx.compose.material.icons.filled.LocalTaxi
import androidx.compose.material.icons.filled.Luggage
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Park
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RamenDining
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.RequestQuote
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.Toll
import androidx.compose.material.icons.filled.Train
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.material.icons.filled.Work
import androidx.compose.ui.graphics.vector.ImageVector
import com.pennywiseai.tracker.R

/**
 * The icons a user can give a category, grouped as the "Choose an icon" picker
 * shows them.
 *
 * A pick is stored in [com.pennywiseai.tracker.data.database.entity.CategoryEntity.icon]
 * as `icon:<key>`, next to the keyboard emoji that column already holds (#760),
 * so no schema or backup change is needed. Keys are stored data: never rename
 * or remove one. A key this build doesn't know (written by a newer one) resolves
 * to null and the category falls back to its default icon, never to the raw text.
 */
object CategoryIconLibrary {

    const val PREFIX = "icon:"

    data class PickableIcon(val key: String, @StringRes val label: Int, val vector: ImageVector) {
        val stored: String get() = PREFIX + key
    }

    data class Section(@StringRes val title: Int, val icons: List<PickableIcon>)

    /** A stored `icon` value, decoded. */
    sealed interface Choice {
        data class Emoji(val emoji: String) : Choice
        data class Vector(val icon: PickableIcon) : Choice
    }

    /** True for a picked-icon value, known to this build or not. */
    fun isIconKey(stored: String?): Boolean = stored?.startsWith(PREFIX) == true

    /** [stored] as an emoji or a known icon; null for blank or an unknown key. */
    fun parse(stored: String?): Choice? = when {
        stored.isNullOrBlank() -> null
        isIconKey(stored) -> byKey[stored.removePrefix(PREFIX)]?.let(Choice::Vector)
        else -> Choice.Emoji(stored)
    }

    fun vectorFor(stored: String?): ImageVector? = (parse(stored) as? Choice.Vector)?.icon?.vector

    fun emojiFor(stored: String?): String? = (parse(stored) as? Choice.Emoji)?.emoji

    private fun icon(key: String, @StringRes label: Int, vector: ImageVector) = PickableIcon(key, label, vector)

    val sections: List<Section> = listOf(
        Section(
            R.string.category_icon_section_money,
            listOf(
                icon("bank", R.string.category_icon_bank, Icons.Default.AccountBalance),
                icon("wallet", R.string.category_icon_wallet, Icons.Default.AccountBalanceWallet),
                icon("cash", R.string.category_icon_cash, Icons.Default.Payments),
                icon("card", R.string.category_icon_card, Icons.Default.CreditCard),
                icon("piggy_bank", R.string.category_icon_piggy_bank, Icons.Default.Savings),
                icon("coins", R.string.category_icon_coins, Icons.Default.Toll),
                icon("investing", R.string.category_icon_investing, Icons.AutoMirrored.Filled.TrendingUp),
                icon("atm", R.string.category_icon_atm, Icons.Default.LocalAtm),
                icon("exchange", R.string.category_icon_exchange, Icons.Default.CurrencyExchange),
                icon("protected", R.string.category_icon_protected, Icons.Default.Shield),
                icon("bill", R.string.category_icon_bill, Icons.Default.ReceiptLong),
                icon("receipt", R.string.category_icon_receipt, Icons.Default.Receipt),
                icon("quote", R.string.category_icon_quote, Icons.Default.RequestQuote)
            )
        ),
        Section(
            R.string.category_icon_section_food,
            listOf(
                icon("eating_out", R.string.category_icon_eating_out, Icons.Default.Restaurant),
                icon("coffee", R.string.category_icon_coffee, Icons.Default.LocalCafe),
                icon("tea", R.string.category_icon_tea, Icons.Default.EmojiFoodBeverage),
                icon("fast_food", R.string.category_icon_fast_food, Icons.Default.Fastfood),
                icon("pizza", R.string.category_icon_pizza, Icons.Default.LocalPizza),
                icon("noodles", R.string.category_icon_noodles, Icons.Default.RamenDining),
                icon("bakery", R.string.category_icon_bakery, Icons.Default.BakeryDining),
                icon("ice_cream", R.string.category_icon_ice_cream, Icons.Default.Icecream),
                icon("cake", R.string.category_icon_cake, Icons.Default.Cake),
                icon("delivery", R.string.category_icon_delivery, Icons.Default.DeliveryDining),
                icon("drinks", R.string.category_icon_drinks, Icons.Default.LocalBar),
                icon("wine", R.string.category_icon_wine, Icons.Default.WineBar)
            )
        ),
        Section(
            R.string.category_icon_section_shopping,
            listOf(
                icon("shopping", R.string.category_icon_shopping, Icons.Default.ShoppingCart),
                icon("bag", R.string.category_icon_bag, Icons.Default.ShoppingBag),
                icon("basket", R.string.category_icon_basket, Icons.Default.ShoppingBasket),
                icon("store", R.string.category_icon_store, Icons.Default.Storefront),
                icon("gift", R.string.category_icon_gift, Icons.Default.CardGiftcard),
                icon("discount", R.string.category_icon_discount, Icons.Default.LocalOffer),
                icon("clothes", R.string.category_icon_clothes, Icons.Default.Checkroom),
                icon("beauty", R.string.category_icon_beauty, Icons.Default.Face),
                icon("jewellery", R.string.category_icon_jewellery, Icons.Default.Diamond)
            )
        ),
        Section(
            R.string.category_icon_section_transport,
            listOf(
                icon("car", R.string.category_icon_car, Icons.Default.DirectionsCar),
                icon("taxi", R.string.category_icon_taxi, Icons.Default.LocalTaxi),
                icon("bus", R.string.category_icon_bus, Icons.Default.DirectionsBus),
                icon("train", R.string.category_icon_train, Icons.Default.Train),
                icon("bike", R.string.category_icon_bike, Icons.AutoMirrored.Filled.DirectionsBike),
                icon("motorbike", R.string.category_icon_motorbike, Icons.Default.TwoWheeler),
                icon("fuel", R.string.category_icon_fuel, Icons.Default.LocalGasStation),
                icon("ev_charging", R.string.category_icon_ev_charging, Icons.Default.EvStation),
                icon("parking", R.string.category_icon_parking, Icons.Default.LocalParking),
                icon("plane", R.string.category_icon_plane, Icons.Default.Flight),
                icon("hotel", R.string.category_icon_hotel, Icons.Default.Hotel),
                icon("luggage", R.string.category_icon_luggage, Icons.Default.Luggage),
                icon("beach", R.string.category_icon_beach, Icons.Default.BeachAccess),
                icon("map", R.string.category_icon_map, Icons.Default.Map)
            )
        ),
        Section(
            R.string.category_icon_section_home,
            listOf(
                icon("home", R.string.category_icon_home, Icons.Default.Home),
                icon("apartment", R.string.category_icon_apartment, Icons.Default.Apartment),
                icon("phone", R.string.category_icon_phone, Icons.Default.Smartphone),
                icon("electricity", R.string.category_icon_electricity, Icons.Default.Bolt),
                icon("water", R.string.category_icon_water, Icons.Default.WaterDrop),
                icon("gas", R.string.category_icon_gas, Icons.Default.LocalFireDepartment),
                icon("internet", R.string.category_icon_internet, Icons.Default.Wifi),
                icon("tv", R.string.category_icon_tv, Icons.Default.Tv),
                icon("furniture", R.string.category_icon_furniture, Icons.Default.Chair),
                icon("repairs", R.string.category_icon_repairs, Icons.Default.Build),
                icon("cleaning", R.string.category_icon_cleaning, Icons.Default.CleaningServices),
                icon("laundry", R.string.category_icon_laundry, Icons.Default.LocalLaundryService)
            )
        ),
        Section(
            R.string.category_icon_section_health,
            listOf(
                icon("health", R.string.category_icon_health, Icons.Default.HealthAndSafety),
                icon("hospital", R.string.category_icon_hospital, Icons.Default.LocalHospital),
                icon("medicine", R.string.category_icon_medicine, Icons.Default.Medication),
                icon("pharmacy", R.string.category_icon_pharmacy, Icons.Default.LocalPharmacy),
                icon("vaccine", R.string.category_icon_vaccine, Icons.Default.Vaccines),
                icon("gym", R.string.category_icon_gym, Icons.Default.FitnessCenter),
                icon("wellness", R.string.category_icon_wellness, Icons.Default.SelfImprovement),
                icon("spa", R.string.category_icon_spa, Icons.Default.Spa)
            )
        ),
        Section(
            R.string.category_icon_section_people,
            listOf(
                icon("work", R.string.category_icon_work, Icons.Default.Work),
                icon("business", R.string.category_icon_business, Icons.Default.BusinessCenter),
                icon("education", R.string.category_icon_education, Icons.Default.School),
                icon("books", R.string.category_icon_books, Icons.AutoMirrored.Filled.MenuBook),
                icon("people", R.string.category_icon_people, Icons.Default.Groups),
                icon("family", R.string.category_icon_family, Icons.Default.FamilyRestroom),
                icon("kids", R.string.category_icon_kids, Icons.Default.ChildCare),
                icon("elderly", R.string.category_icon_elderly, Icons.Default.Elderly),
                icon("pets", R.string.category_icon_pets, Icons.Default.Pets),
                icon("deal", R.string.category_icon_deal, Icons.Default.Handshake),
                icon("id_card", R.string.category_icon_id_card, Icons.Default.Badge),
                icon("calendar", R.string.category_icon_calendar, Icons.Default.CalendarMonth),
                icon("charity", R.string.category_icon_charity, Icons.Default.VolunteerActivism)
            )
        ),
        Section(
            R.string.category_icon_section_tech,
            listOf(
                icon("laptop", R.string.category_icon_laptop, Icons.Default.Laptop),
                icon("computer", R.string.category_icon_computer, Icons.Default.Computer),
                icon("headphones", R.string.category_icon_headphones, Icons.Default.Headphones),
                icon("ai", R.string.category_icon_ai, Icons.Default.SmartToy),
                icon("code", R.string.category_icon_code, Icons.Default.Code),
                icon("cloud", R.string.category_icon_cloud, Icons.Default.Cloud),
                icon("subscriptions", R.string.category_icon_subscriptions, Icons.Default.Subscriptions),
                icon("camera", R.string.category_icon_camera, Icons.Default.PhotoCamera)
            )
        ),
        Section(
            R.string.category_icon_section_leisure,
            listOf(
                icon("games", R.string.category_icon_games, Icons.Default.SportsEsports),
                icon("cinema", R.string.category_icon_cinema, Icons.Default.Movie),
                icon("music", R.string.category_icon_music, Icons.Default.MusicNote),
                icon("sports", R.string.category_icon_sports, Icons.Default.SportsSoccer),
                icon("hiking", R.string.category_icon_hiking, Icons.Default.Hiking),
                icon("park", R.string.category_icon_park, Icons.Default.Park),
                icon("art", R.string.category_icon_art, Icons.Default.Palette),
                icon("party", R.string.category_icon_party, Icons.Default.Celebration),
                icon("tickets", R.string.category_icon_tickets, Icons.Default.ConfirmationNumber),
                icon("casino", R.string.category_icon_casino, Icons.Default.Casino),
                icon("world", R.string.category_icon_world, Icons.Default.Public),
                icon("star", R.string.category_icon_star, Icons.Default.Star),
                icon("heart", R.string.category_icon_heart, Icons.Default.Favorite)
            )
        ),
        Section(
            R.string.category_icon_section_other,
            listOf(
                icon("category", R.string.category_icon_category, Icons.Default.Category),
                icon("idea", R.string.category_icon_idea, Icons.Default.Lightbulb),
                icon("flag", R.string.category_icon_flag, Icons.Default.Flag),
                icon("other", R.string.category_icon_other, Icons.Default.MoreHoriz)
            )
        )
    )

    private val byKey: Map<String, PickableIcon> = sections.flatMap { it.icons }.associateBy { it.key }
}
