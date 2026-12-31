import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.shared.LightServiceMethod.DeviceKeyEvent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The host may use `componentToRelaunch` to return to the tool after showing the volume modal.
 * The server must only forward a target owned by the calling UID.
 */
class DeviceKeyEventRelaunchTest {
    private val toolUid = 10_123
    private val toolPackage = "com.example.tool"
    private val packagesByUid = mapOf(toolUid to listOf(toolPackage))

    private val delivered = mutableListOf<Pair<Int, DeviceKeyEvent.Request>>()
    private lateinit var originalHandler: (Int, DeviceKeyEvent.Request) -> Unit

    @BeforeTest
    fun captureHostHandler() {
        originalHandler = LightSdkServer.onDeviceKeyEvent
        LightSdkServer.onDeviceKeyEvent = { uid, request -> delivered += uid to request }
    }

    @AfterTest
    fun restoreHostHandler() {
        LightSdkServer.onDeviceKeyEvent = originalHandler
    }

    private fun volumeUp(componentToRelaunch: String?) =
        DeviceKeyEvent.Request(
            keyCode = KEYCODE_VOLUME_UP,
            repeatCount = 0,
            action = ACTION_DOWN,
            characters = null,
            unicodeChar = 0,
            componentToRelaunch = componentToRelaunch,
        )

    private fun deliver(
        request: DeviceKeyEvent.Request,
        packagesForUid: (Int) -> List<String> = { packagesByUid[it].orEmpty() },
    ) = LightSdkServer.deliverDeviceKeyEvent(toolUid, request, packagesForUid)

    @Test
    fun `a tool's own component is passed on to relaunch`() {
        val request = volumeUp("$toolPackage/com.thelightphone.sdk.LightActivity")

        deliver(request)

        assertEquals(listOf(toolUid to request), delivered)
    }

    @Test
    fun `another app's component is not passed on, but the key still is`() {
        val request = volumeUp("com.example.other/.MainActivity")

        deliver(request)

        assertEquals(listOf(toolUid to request.copy(componentToRelaunch = null)), delivered)
    }

    @Test
    fun `a package that only shares the tool's name prefix is not the tool's`() {
        val request = volumeUp("$toolPackage.other/.MainActivity")

        deliver(request)

        assertEquals(listOf(toolUid to request.copy(componentToRelaunch = null)), delivered)
    }

    @Test
    fun `malformed components are not passed on`() {
        val requests = listOf(
            toolPackage,
            "$toolPackage/",
            "$toolPackage/.",
            "$toolPackage/ ",
            "$toolPackage/.Main/Extra",
        ).map(::volumeUp)

        requests.forEach { deliver(it) }

        assertEquals(requests.map { toolUid to it.copy(componentToRelaunch = null) }, delivered)
    }

    @Test
    fun `an absent relaunch component leaves the key event unchanged`() {
        val request = volumeUp(null)

        deliver(request) { error("No UID lookup is needed without a relaunch target") }

        assertEquals(listOf(toolUid to request), delivered)
    }

    @Test
    fun `a relaunch component is not passed on when the UID has no packages`() {
        val request = volumeUp("$toolPackage/.MainActivity")

        deliver(request) { emptyList() }

        assertEquals(listOf(toolUid to request.copy(componentToRelaunch = null)), delivered)
    }

    @Test
    fun `a second package sharing the calling UID can be relaunched`() {
        val companionPackage = "com.example.companion"
        val request = volumeUp("$companionPackage/.MainActivity")

        deliver(request) { uid ->
            if (uid == toolUid) listOf(toolPackage, companionPackage) else emptyList()
        }

        assertEquals(listOf(toolUid to request), delivered)
    }

    private companion object {
        // android.view.KeyEvent values; plain JVM tests cannot read the stubbed constants.
        const val KEYCODE_VOLUME_UP = 24
        const val ACTION_DOWN = 0
    }
}
