import com.thelightphone.sdk.server.installer.PurgeUninstallCheck
import com.thelightphone.sdk.server.installer.checkPurgeUninstall
import kotlin.test.Test
import kotlin.test.assertEquals

class PurgeUninstallCheckTest {
    private val host = "com.lightos"
    private val hostUid = 10_100

    private fun target(packageName: String = "example.tool", uid: Int?, sdkTool: Boolean = true) =
        checkPurgeUninstall(packageName, host, hostUid, uid) { sdkTool }

    @Test
    fun `a package that is already gone counts as purged`() {
        assertEquals(PurgeUninstallCheck.AlreadyRemoved, target(uid = null))
        assertEquals(PurgeUninstallCheck.AlreadyRemoved, target(uid = null, sdkTool = false))
    }

    @Test
    fun `the host, its shared uid and system packages are protected`() {
        assertEquals(PurgeUninstallCheck.Protected, target(packageName = host, uid = hostUid))
        assertEquals(PurgeUninstallCheck.Protected, target(uid = hostUid))
        assertEquals(PurgeUninstallCheck.Protected, target(uid = 1000))
    }

    @Test
    fun `only an installed SDK tool is removed`() {
        assertEquals(PurgeUninstallCheck.NotAnSdkTool, target(uid = 10_200, sdkTool = false))
        assertEquals(PurgeUninstallCheck.Removable, target(uid = 10_200))
    }
}
