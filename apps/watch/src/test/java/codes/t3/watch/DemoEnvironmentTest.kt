package codes.t3.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DemoEnvironmentTest {
  @Test
  fun supportsApprovalsRepliesAndStateTransitionsOffline() {
    val demo = DemoEnvironment()
    assertEquals(1, demo.snapshot().attention)
    val initial = demo.detail("demo-1")
    val approval = initial.approval
    assertNotNull(approval)

    demo.applyAction("demo-1", ThreadAction.approve("demo-1", approval!!, accept = true))
    assertEquals(0, demo.snapshot().attention)
    assertNull(demo.detail("demo-1").approval)

    demo.applyAction("demo-1", ThreadAction.reply("demo-1", "Check tests"))
    assertEquals("Check tests", demo.detail("demo-1").page.rows[demo.detail("demo-1").page.rows.size - 2].text)

    demo.applyAction("demo-1", ThreadAction.settle("demo-1", "r1"))
    assertEquals(true, demo.detail("demo-1").settled)
    demo.applyAction("demo-1", ThreadAction.reopen("demo-1"))
    assertEquals(false, demo.detail("demo-1").settled)
  }
}
