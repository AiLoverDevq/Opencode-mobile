package dev.openport.harness.console

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ConsoleRunnerTest {
    private fun folder() = Files.createTempDirectory("console-test").toFile().apply { deleteOnExit() }
    @Test fun echoAndErrorAreActualProcessResults() {
        val dir = folder()
        val echo = ConsoleRunner(dir, "/bin/sh", "/usr/bin/setsid").run("echo CONSOLE_OK")
        assertEquals("CONSOLE_OK\n", echo.output)
        assertEquals(0, echo.exit)
        val error = ConsoleRunner(dir, "/bin/sh", "/usr/bin/setsid").run("echo BROKEN >&2; exit 7")
        assertEquals("BROKEN\n", error.output)
        assertEquals(7, error.exit)
    }
    @Test fun runningCommandDeliversProgressAndBoundedOutput() {
        val runner = ConsoleRunner(folder(), "/bin/sh", "/usr/bin/setsid", maxOutput = 128)
        var calls = 0
        val result = runner.run("i=0; while [ \$i -lt 100 ]; do echo LONG_OUTPUT; i=\$((i+1)); done") { calls++ }
        assertTrue(calls > 0)
        assertTrue(result.output.endsWith("[saída limitada]"))
        assertTrue(result.output.length < 160)
    }
    @Test fun timeoutKillsProcessGroup() {
        val result = ConsoleRunner(folder(), "/bin/sh", "/usr/bin/setsid", timeoutMs = 100)
            .run("sleep 20")
        assertTrue(result.timedOut)
        assertFalse(result.cancelled)
    }
    @Test fun cancelKillsChildAndDoesNotAllowLateWrite() {
        val dir = folder()
        val runner = ConsoleRunner(dir, "/bin/sh", "/usr/bin/setsid")
        val ready = CountDownLatch(1)
        val done = CountDownLatch(1)
        val answer = AtomicReference<ConsoleRunner.Result>()
        Thread {
            answer.set(runner.run("echo READY; sleep 1; echo BAD > late.txt") { ready.countDown() })
            done.countDown()
        }.start()
        assertTrue(ready.await(3, TimeUnit.SECONDS))
        runner.cancel()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertTrue(answer.get().cancelled)
        // A timed observer checks the absence of a late child-process side effect.
        CountDownLatch(1).await(1300, TimeUnit.MILLISECONDS)
        assertFalse(dir.resolve("late.txt").exists())
    }
    @Test fun cancellationBeforeStartDoesNotExecute() {
        val dir = folder()
        val runner = ConsoleRunner(dir, "/bin/sh", "/usr/bin/setsid")
        runner.cancel()
        assertTrue(runner.run("touch NEVER").cancelled)
        assertFalse(dir.resolve("NEVER").exists())
    }
    @Test fun rejectsInvalidInputWithoutExecuting() {
        for (text in listOf("", " ", "x".repeat(8001), "echo\u0000bad")) {
            try {
                ConsoleRunner(folder(), "/bin/sh", "/usr/bin/setsid").run(text)
                fail("invalid command accepted")
            } catch (_: IllegalArgumentException) {}
        }
    }
}
