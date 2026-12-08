package com.seeksky.yourdevice

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageCommandsTest {
    @Test
    fun `actions and verification use only the selected space`() {
        val name = "example.testing"
        val selected = 10
        val read = listOf("list", "packages", "--user", "$selected")

        PackageAction.entries.forEach { action ->
            val calls = mutableListOf<List<String>>()
            val commands = PackageCommands { args ->
                calls += args
                when (args) {
                    read + name -> CommandResult(0, if (calls.size == 1) "package:$name" else "package:$name.other")
                    read + listOf("-e", name), read + listOf("-d", name) -> CommandResult(0, "package:$name")
                    listOf(action.command, "--user", "$selected", name) -> CommandResult(0, "Success")
                    else -> error("Unexpected command $args")
                }
            }

            commands.change(selected, name, action)

            assertEquals(read + name, calls[0])
            assertEquals(listOf(action.command, "--user", "$selected", name), calls[1])
            when (action) {
                PackageAction.UNINSTALL -> assertEquals(read + name, calls[2])
                PackageAction.CLEAR -> assertEquals(2, calls.size)
                PackageAction.DISABLE -> assertEquals(read + listOf("-d", name), calls[2])
                PackageAction.ENABLE -> assertEquals(read + listOf("-e", name), calls[2])
            }
        }
    }

    @Test
    fun `failed package read cannot verify an uninstall even with a zero exit status`() {
        val name = "example.testing"
        var call = 0
        val commands = PackageCommands {
            when (++call) {
                1 -> CommandResult(0, "package:$name")
                2 -> CommandResult(0, "Success")
                else -> CommandResult(0, "Error: Shell does not have permission to access user 10")
            }
        }

        val failure = assertThrows(IOException::class.java) { commands.change(10, name, PackageAction.UNINSTALL) }

        assertTrue(failure.message.orEmpty().contains("无法核实"))
        assertTrue(failure.message.orEmpty().contains("permission to access user 10"))
    }

    @Test
    fun `a partial package name match does not submit the requested action`() {
        var calls = 0
        val commands = PackageCommands {
            calls++
            CommandResult(0, "package:example.testing.other")
        }

        assertThrows(IOException::class.java) { commands.change(10, "example.testing", PackageAction.CLEAR) }

        assertEquals(1, calls)
    }

    @Test
    fun `space names and distinct Android user ids are retained`() {
        val commands = PackageCommands { args ->
            assertEquals(listOf("list", "users"), args)
            CommandResult(0, "Users:\n\tUserInfo{12:应用:分身:1030} running\n\tUserInfo{0:主空间:13} running")
        }

        assertEquals(listOf(DeviceSpace(0, "主空间"), DeviceSpace(12, "应用:分身")), commands.spaces())
    }

    @Test
    fun `clone profiles keep their actual parent and exclude parallel spaces`() {
        val output = """
            1: id=10, name=隐私空间, type=full.SECONDARY, flags=FULL|HW_HIDDENSPACE|INITIALIZED (running)
            2: id=100, name=平行空间, type=full.SECONDARY, flags=FULL|INITIALIZED|PARALLEL_SPACE (parentId=0)
            3: id=128, name=分身应用, type=full.SECONDARY, flags=CLONED_PROFILE|FULL|INITIALIZED (parentId=0) (running)
            4: id=129, name=Clone, type=profile.CLONE, flags=PROFILE|INITIALIZED (parentId=12)
        """.trimIndent()

        assertEquals(mapOf(128 to 0, 129 to 12), parseCloneParents(output))
    }

    @Test
    fun `install existing verifies the clone and does not reinstall on retry`() {
        val name = "example.testing"
        val calls = mutableListOf<List<String>>()
        var installed = false
        val commands = PackageCommands { args ->
            calls.add(args)
            when (args) {
                listOf("list", "packages", "--user", "0", name) -> CommandResult(0, "package:$name")
                listOf("list", "packages", "--user", "128", name) -> CommandResult(0, if (installed) "package:$name" else "")
                listOf("install-existing", "--user", "128", name) -> {
                    installed = true
                    CommandResult(0, "Package $name installed for user: 128")
                }
                else -> error("Unexpected command $args")
            }
        }

        assertTrue(commands.installExisting(0, 128, name))
        assertEquals(listOf("list", "packages", "--user", "128", name), calls.last())
        assertEquals(false, commands.installExisting(0, 128, name))
        assertEquals(1, calls.count { it.first() == "install-existing" })
    }

    @Test
    fun `a successful shell response alone does not confirm clone installation`() {
        val name = "example.testing"
        val commands = PackageCommands { args ->
            when (args) {
                listOf("list", "packages", "--user", "0", name) -> CommandResult(0, "package:$name")
                listOf("list", "packages", "--user", "128", name) -> CommandResult(0, "")
                listOf("install-existing", "--user", "128", name) -> CommandResult(0, "Package $name installed for user: 128")
                else -> error("Unexpected command $args")
            }
        }

        assertThrows(IOException::class.java) { commands.installExisting(0, 128, name) }
    }
}
