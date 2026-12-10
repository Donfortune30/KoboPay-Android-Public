package com.kobopay.app.data

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.vector.ImageVector

/** Static service-category icons only; wallet balances and activity come from the backend. */
data class PaymentCategory(
    val name: String,
    val icon: ImageVector
)

object DemoData {
    val paymentCategories = listOf(
        PaymentCategory("Airtime", Icons.Filled.PhoneAndroid),
        PaymentCategory("Data", Icons.Filled.Wifi),
        PaymentCategory("Electricity", Icons.Filled.ElectricBolt),
        PaymentCategory("TV", Icons.Filled.Tv),
        PaymentCategory("Waste Management", Icons.Filled.Delete),
        PaymentCategory("Exam PINs", Icons.Filled.School)
    )
}
