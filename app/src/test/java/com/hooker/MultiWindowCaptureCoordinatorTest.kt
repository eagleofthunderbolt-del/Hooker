package com.hooker
import org.junit.Assert.*
import org.junit.Test
class MultiWindowCaptureCoordinatorTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private fun w(id:Int,pkg:String?)=WindowDescriptor(id,1,"[0,0,500,400]",pkg)
 private fun run(ws:List<WindowDescriptor>?,root:(WindowDescriptor)->String?,dump:(WindowDescriptor)->String)=MultiWindowCaptureCoordinator.capture(ws,targets,2,root,dump)
 @Test fun twoSamePackageWindowsAreCaptured(){val r=run(listOf(w(1,targets.first()),w(2,targets.first())),{it.packageName},{"tree"});assertEquals(CoverageStatus.COMPLETE,r.status);assertEquals(2,r.capturedWindows)}
 @Test fun nonTargetIsExcluded(){val r=run(listOf(w(1,targets.first()),w(2,"com.android.systemui"),w(3,targets.first())),{it.packageName},{"tree"});assertEquals(CoverageStatus.COMPLETE,r.status);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})}
 @Test fun windowRootsDoNotDependOnActiveRoot(){val r=run(listOf(w(1,targets.first()),w(2,targets.first())),{it.packageName},{"tree"});assertEquals(2,r.capturedWindows)}
 @Test fun emptyOrUnavailableListIsUnavailable(){assertEquals(CoverageStatus.UNAVAILABLE,run(emptyList(),{it.packageName},{"tree"}).status);assertEquals(CoverageStatus.UNAVAILABLE,run(null,{it.packageName},{"tree"}).status)}
 @Test fun duplicateIdsAreCapturedOnce(){val r=run(listOf(w(1,targets.first()),w(1,targets.first()),w(2,targets.first())),{it.packageName},{"tree"});assertEquals(2,r.capturedWindows);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.DUPLICATE})}
 @Test fun onePaneIsPartial(){assertEquals(CoverageStatus.PARTIAL,run(listOf(w(1,targets.first())),{it.packageName},{"tree"}).status)}
 @Test fun partialDumpFailureIsPartial(){val r=run(listOf(w(1,targets.first()),w(2,targets.first())),{it.packageName}){if(it.id==2)error("dump") else "tree"};assertEquals(CoverageStatus.PARTIAL,r.status)}
 @Test fun allRootFailuresAreFailed(){assertEquals(CoverageStatus.FAILED,run(listOf(w(1,targets.first()),w(2,targets.first())),{null},{"tree"}).status)}
}
class CaptureSessionStateTest {
 @Test fun consumesArmExactlyOnce(){val s=CaptureSessionState();s.arm();assertTrue(s.beginAttempt());s.finish("two panes",true);assertFalse(s.beginAttempt());assertEquals(CaptureStatus.CAPTURED,s.status)}
 @Test fun partialIsNotComplete(){val s=CaptureSessionState();s.arm();s.finish("one pane",false);assertEquals(CaptureStatus.PARTIAL_COVERAGE,s.status)}
 @Test fun retryTerminalDisarms(){val s=CaptureSessionState();s.arm();s.rootFailure(false);assertTrue(s.beginAttempt());s.rootFailure(true);assertFalse(s.beginAttempt());assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION,s.status)}
 @Test fun dumperFailureClearsOutput(){val s=CaptureSessionState();s.arm();s.finish("old",true);s.arm();s.fail();assertNull(s.retainedOutput)}
 @Test fun interruptionAndDestructionDisarm(){val i=CaptureSessionState();i.arm();i.interrupt();assertFalse(i.armed);assertEquals(CaptureStatus.FAILED_SERVICE_INTERRUPTED,i.status);val d=CaptureSessionState();d.arm();d.destroy();assertFalse(d.armed);assertEquals(CaptureStatus.FAILED_SERVICE_STOPPED,d.status)}
}
