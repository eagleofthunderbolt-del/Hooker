package com.hooker

import org.junit.Assert.*
import org.junit.Test

class MultiWindowCaptureCoordinatorTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private fun w(id:Int,pkg:String?,type:Int=1)=WindowDescriptor(id,type,"[0,0,500,400]",pkg)
 @Test fun capturesTwoSamePackageTargetWindows(){
  val r=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(2,targets.first())),targets,minimumTargetWindowsForCompleteCoverage=2,root={it.packageName},dump={"tree-${it.id}"})
  assertEquals(CoverageStatus.COMPLETE,r.status);assertEquals(2,r.capturedWindows)
 }
 @Test fun excludesNonTargetWindow(){
  val r=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(2,"com.android.systemui"),w(3,targets.first())),targets,minimumTargetWindowsForCompleteCoverage=2,root={it.packageName},dump={"tree"})
  assertEquals(CoverageStatus.COMPLETE,r.status);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun activeRootNotRequiredWhenWindowRootsAreAvailable(){
  val r=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(2,targets.first())),targets,{it.packageName},{"tree"})
  assertEquals(2,r.capturedWindows)
 }
 @Test fun emptyOrUnavailableListIsNotComplete(){
  assertEquals(CoverageStatus.UNAVAILABLE,MultiWindowCaptureCoordinator.capture(emptyList(),targets,{it.packageName},{"tree"}).status)
  assertEquals(CoverageStatus.UNAVAILABLE,MultiWindowCaptureCoordinator.capture(null,targets,{it.packageName},{"tree"}).status)
 }
 @Test fun duplicateIdsAreCapturedOnce(){
  val r=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(1,targets.first()),w(2,targets.first())),targets,{it.packageName},{"tree"})
  assertEquals(2,r.capturedWindows);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.DUPLICATE})
 }
 @Test fun onePaneIsPartialForDualPaneAcceptance(){
  val r=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first())),targets,{it.packageName},{"tree"})
  assertEquals(CoverageStatus.PARTIAL,r.status)
 }
 @Test fun partialDumpFailureAndAllRootFailuresAreNotComplete(){
  val partial=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(2,targets.first())),targets,minimumTargetWindowsForCompleteCoverage=2,root={it.packageName},dump={if(it.id==2)error("dump") else "tree"}
  assertEquals(CoverageStatus.PARTIAL,partial.status)
  val failed=MultiWindowCaptureCoordinator.capture(listOf(w(1,targets.first()),w(2,targets.first())),targets,minimumTargetWindowsForCompleteCoverage=2,root={null},dump={"tree"})
  assertEquals(CoverageStatus.FAILED,failed.status)
 }
}

class CaptureSessionStateTest {
 @Test fun consumesArmExactlyOnce(){
  val s=CaptureSessionState();s.arm();assertTrue(s.beginAttempt());s.finish("two panes",true)
  assertFalse(s.beginAttempt());assertEquals(CaptureStatus.CAPTURED,s.status)
 }
 @Test fun partialResultIsNotCaptured(){
  val s=CaptureSessionState();s.arm();s.finish("one pane",false);assertEquals(CaptureStatus.PARTIAL_COVERAGE,s.status)
 }
 @Test fun retryTerminalTransitionDisarms(){
  val s=CaptureSessionState();s.arm();s.rootFailure(false);assertTrue(s.beginAttempt());s.rootFailure(true)
  assertFalse(s.beginAttempt());assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION,s.status)
 }
 @Test fun dumperFailureClearsRetainedOutput(){
  val s=CaptureSessionState();s.arm();s.finish("old",true);s.arm();s.fail();assertNull(s.retainedOutput)
 }
 @Test fun interruptionAndDestructionDisarmAndClearOutput(){
  val i=CaptureSessionState();i.arm();i.interrupt();assertFalse(i.armed);assertEquals(CaptureStatus.FAILED_SERVICE_INTERRUPTED,i.status)
  val d=CaptureSessionState();d.arm();d.destroy();assertFalse(d.armed);assertEquals(CaptureStatus.FAILED_SERVICE_STOPPED,d.status)
 }
}
