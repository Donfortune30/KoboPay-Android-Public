package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.WithdrawalApi
import com.kobopay.app.data.withdrawals.WithdrawalDataSource
import com.kobopay.app.ui.navigation.Routes
import com.kobopay.app.ui.navigation.mainRoutes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression guard: ordinary wallet customers must NEVER see or reach operator
 * Paystack transfer OTP approval controls.
 */
class OperatorSurfaceIsolationTest {

    private val forbiddenTokens = listOf("operator", "finalize", "approvepayout", "transferotp")

    private fun mainSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath")
        )
        val existing = candidates.firstOrNull { it.isFile }
        assertTrue("Missing source file $relativePath (cwd=${File(".").absolutePath})", existing != null)
        return existing!!.readText()
    }

    @Test
    fun customerRoutesAndBottomNavExposeNoOperatorDestinations() {
        val routeValues = Routes::class.java.declaredFields
            .filter { it.type == String::class.java }
            .map { field ->
                field.isAccessible = true
                field.get(null) as String
            }
        assertTrue(routeValues.isNotEmpty())
        routeValues.forEach { route ->
            val normalized = route.lowercase().replace("-", "").replace("_", "")
            forbiddenTokens.forEach { token ->
                assertFalse("customer route '$route' must not reference '$token'", normalized.contains(token))
            }
        }
        // Routes.OTP is exclusively the phone-number verification screen during sign-in.
        assertEquals("otp", Routes.OTP)
        assertEquals(
            setOf(Routes.HOME, Routes.WALLET, Routes.PAYMENTS, Routes.PROFILE),
            mainRoutes
        )
    }

    @Test
    fun customerWithdrawalApiAndDataSourceHaveNoOperatorApprovalMethods() {
        for (clazz in listOf(WithdrawalApi::class.java, WithdrawalDataSource::class.java)) {
            val methods = clazz.declaredMethods.map { it.name.lowercase() }
            assertTrue(methods.isNotEmpty())
            methods.forEach { name ->
                forbiddenTokens.forEach { token ->
                    assertFalse("${clazz.simpleName}.$name must not expose $token", name.contains(token))
                }
                assertFalse(name.contains("submitotp"))
                assertFalse(name.contains("finalizetransfer"))
            }
        }
    }

    @Test
    fun customerContainerAppNavAndReceiptScreenNeverWireOperatorClientOrOtpInput() {
        val container = mainSource("com/kobopay/app/AppContainer.kt")
        assertFalse(container.contains("OperatorApprovalClient"))
        assertFalse(container.contains("data.operator"))
        assertFalse(container.contains("/v1/operator"))

        val appNav = mainSource("com/kobopay/app/ui/KoboPayApp.kt")
        assertFalse(appNav.contains("OperatorApproval", ignoreCase = true))
        assertFalse(appNav.contains("/v1/operator"))
        assertFalse(appNav.contains("data.operator"))

        val bottomBar = mainSource("com/kobopay/app/ui/navigation/KoboPayBottomBar.kt")
        assertFalse(bottomBar.contains("operator", ignoreCase = true))
        assertFalse(bottomBar.contains("approve", ignoreCase = true))

        val detailScreen = mainSource("com/kobopay/app/ui/screens/WithdrawalDetailScreen.kt")
        val formLogic = mainSource("com/kobopay/app/ui/withdrawals/WithdrawalFormLogic.kt")
        // Read-only status label is expected; interactive OTP capture/approval is forbidden.
        // (The read-only OTP status copy lives in the shared status logic the receipt renders.)
        assertTrue(formLogic.contains("Awaiting Paystack transfer OTP approval"))
        assertTrue(detailScreen.contains("providerStageLabel"))
        assertFalse(detailScreen.contains("OperatorApprovalClient"))
        assertFalse(detailScreen.contains("OutlinedTextField"))
        assertFalse(detailScreen.contains("TextField("))
        assertFalse(detailScreen.contains("onApprove"))
        assertFalse(detailScreen.contains("submitOtp"))
        assertFalse(detailScreen.contains("finalizeTransfer"))
    }
}
