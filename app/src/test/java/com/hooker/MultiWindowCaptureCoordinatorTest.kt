package com.hooker

import org.junit.Assert.*
import org.junit.Test

private fun td(text:String)=TreeDumpResult(text,TreeTraversalSummary(TraversalStatus.COMPLETE,1,1,emptySet()))

class MultiWindowCaptureCoordinatorTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private fun w(id:Int)=WindowDescriptor(id,1,"[0,0,500,400]")
 private data class FakeRoot(val id:Int,val pkg:String?)

 private fun capture(
  windows:List<WindowDescriptor>?,
  roots:Map<Int,FakeRoot?>,
  recycled:MutableList<FakeRoot> = mutableListOf(),
  dumped:MutableList<FakeRoot> = mutableListOf()
 )=MultiWindowCaptureOrchestrator.capture(
  windows=windows,targets=targets,
  acquireRoot={ descriptor -> roots[descriptor.id] },
  packageName={ it.pkg },
  dump={ _,root -> dumped+=root;td("tree-${root.id}") },
  recycle={ recycled+=it }
 )

 @Test fun twoSamePackageWindowsAreCapturedWithoutClaimingTwoPanes(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first())))
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(2,r.capturedWindows)
  assertEquals(0,r.qualifiedPaneCount)
 }
 @Test fun nonTargetIsExcludedOnlyAfterPackageWasRead(){
  val r=capture(listOf(w(1),w(2),w(3)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,"com.android.systemui"),3 to FakeRoot(3,targets.first())))
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertEquals(1,r.records.count{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun unknownRootBlocksCompleteAndRequiresFreshAttempt(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to null))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired);assertEquals(1,r.capturedWindows)
 }
 @Test fun missingPackageIdentityIsUnknownNotNonTarget(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,null),2 to FakeRoot(2,targets.first())))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertFalse(r.records.any{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun fullyIdentifiedNonTargetOnlySnapshotRequestsBoundedRetry(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,"com.android.systemui"),2 to FakeRoot(2,"com.android.systemui")))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired);assertEquals(0,r.capturedWindows)
 }
 @Test fun sameAcquiredRootIsUsedForIdentityAndDumpAndRecycledExactlyOnce(){
  val first=FakeRoot(1,targets.first());val second=FakeRoot(2,targets.first())
  val recycled=mutableListOf<FakeRoot>();val dumped=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ if(it.id==1)first else second },
   packageName={ it.pkg },
   dump={ _,root -> dumped+=root;td("tree-${root.id}") },
   recycle={ recycled+=it }
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertSame(first,dumped[0]);assertSame(second,dumped[1])
  assertSame(first,recycled[0]);assertSame(second,recycled[1]);assertEquals(2,recycled.size)
 }
 @Test fun rootGetterIsInvokedExactlyOncePerWindow(){
  val calls=mutableMapOf<Int,Int>();val recycled=mutableListOf<FakeRoot>()
  val roots=mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first()))
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ d -> calls[d.id]=(calls[d.id]?:0)+1;roots[d.id] },
   packageName={it.pkg},dump={_,root->td("tree-${root.id}")},recycle={recycled+=it}
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(mapOf(1 to 1,2 to 1),calls);assertEquals(2,recycled.size)
 }
 @Test fun unknownPackageRootIsStillRecycledExactlyOnce(){
  val root=FakeRoot(1,null);val recycled=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,2,{root},{it.pkg},{_,_->td("unused")},{recycled+=it})
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertEquals(listOf(root),recycled)
 }
 @Test fun packageIdentityExceptionDoesNotDumpAndStillRecycles(){
  val root=FakeRoot(1,targets.first());val recycled=mutableListOf<FakeRoot>();var dumpCalls=0
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1)),targets,2,{root},{throw IllegalStateException("package read")},{_,_->dumpCalls++;td("tree")},{recycled+=it}
  )
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired)
  assertEquals(0,dumpCalls);assertEquals(listOf(root),recycled)
 }
 @Test fun acquisitionExceptionIsUnknownAndDoesNotInventNonTarget(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ if(it.id==1) error("root getter") else FakeRoot(2,targets.first()) },
   packageName={it.pkg},dump={_,_->td("tree")},recycle={}
  )
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertFalse(r.records.any{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun onePaneIsPartial(){
  val r=capture(listOf(w(1)),mapOf(1 to FakeRoot(1,targets.first())))
  assertEquals(CoverageStatus.PARTIAL,r.status)
 }
 @Test fun dumpFailureFailsAndRecyclesRoot(){
  val root=FakeRoot(1,targets.first());val recycled=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,2,{root},{it.pkg},{_,_->error("dump failed")},{recycled+=it})
  assertEquals(CoverageStatus.FAILED,r.status);assertEquals(listOf(root),recycled)
 }
 @Test fun recycleExceptionDoesNotCauseDoubleRecycleOrLoseCapturedTree(){
  val root=FakeRoot(1,targets.first());var recycleCalls=0
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,1,{root},{it.pkg},{_,_->td("tree")},{recycleCalls++;throw IllegalStateException("recycle")})
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(1,recycleCalls);assertEquals("tree",r.records.single().dump)
 }
 @Test fun emptyOrUnavailableListIsUnavailable(){
  assertEquals(CoverageStatus.UNAVAILABLE,capture(emptyList(),emptyMap()).status)
  assertEquals(CoverageStatus.UNAVAILABLE,capture(null,emptyMap()).status)
 }
 @Test fun duplicateIdsAreCapturedOnce(){
  val r=capture(listOf(w(1),w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first())))
  assertEquals(2,r.capturedWindows);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.DUPLICATE})
 }
}


class CaptureAttemptControllerTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private data class Root(val id:Int,val pkg:String?)
 private fun partialUnknown(tree:String):MultiWindowCaptureResult =
  MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"pane-a"),WindowDescriptor(2,1,"pane-b")),
   targets,2,
   acquireRoot={ if(it.id==1)Root(1,targets.first()) else null },
   packageName={it.pkg},
   dump={_,_->td(tree)},
   recycle={}
  )
 private fun render(r:MultiWindowCaptureResult)=r.records.mapNotNull{it.dump}.joinToString("|")

 @Test fun retryKeepsSessionArmedAndPublishesNoIntermediateOutput(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  val status=controller.record(partialUnknown("stale-pane"),::render)
  assertEquals(CaptureStatus.WAITING_FOR_ROOT,status)
  assertTrue(controller.session.armed)
  assertNull(controller.session.retainedOutput)
  assertEquals(1,controller.attemptCount)
 }
 @Test fun exhaustionRetainsOnlyFinalAttemptsValidatedPaneAsPartial(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  controller.record(partialUnknown("stale-pane"),::render)
  val status=controller.record(partialUnknown("final-pane"),::render)
  assertEquals(CaptureStatus.PARTIAL_COVERAGE,status)
  assertFalse(controller.session.armed)
  assertEquals("final-pane",controller.session.retainedOutput)
  assertFalse(controller.session.retainedOutput!!.contains("stale-pane"))
  assertEquals(2,controller.attemptCount)
 }
 @Test fun exhaustedNoTargetSnapshotFailsAndClearsOutput(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  val noTarget=MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"system")),targets,2,
   acquireRoot={Root(1,"com.android.systemui")},
   packageName={it.pkg},dump={_,_->td("must-not-dump")},recycle={}
  )
  assertEquals(CaptureStatus.WAITING_FOR_ROOT,controller.record(noTarget,::render))
  assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION,controller.record(noTarget,::render))
  assertFalse(controller.session.armed)
  assertNull(controller.session.retainedOutput)
 }
}
