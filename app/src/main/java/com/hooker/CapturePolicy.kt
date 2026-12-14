package com.hooker

internal enum class CaptureStatus { IDLE, ARMED, WAITING_FOR_ROOT, CAPTURED_PANE_UNVERIFIED, PARTIAL_COVERAGE, FAILED_ROOT_VALIDATION, FAILED_CAPTURE, FAILED_SERVICE_INTERRUPTED, FAILED_SERVICE_STOPPED }
internal object CaptureEligibility {
 fun isMatchingTarget(eventPackage:String?,rootPackage:String?,targetPackages:Set<String>):Boolean =
  !eventPackage.isNullOrBlank() && eventPackage==rootPackage && eventPackage in targetPackages
}
internal object CaptureLifecycle {
 fun interruptionStatus(current:CaptureStatus)=if(current==CaptureStatus.ARMED||current==CaptureStatus.WAITING_FOR_ROOT) CaptureStatus.FAILED_SERVICE_INTERRUPTED else current
 fun destructionStatus(current:CaptureStatus)=if(current==CaptureStatus.ARMED||current==CaptureStatus.WAITING_FOR_ROOT) CaptureStatus.FAILED_SERVICE_STOPPED else current
}
internal class RootRetryPolicy(private val maxAttempts:Int=5) {
 init { require(maxAttempts>0) }
 var attemptCount=0; private set
 fun recordFailure():Boolean { if(attemptCount<maxAttempts) attemptCount++; return attemptCount>=maxAttempts }
 fun reset(){attemptCount=0}
}
internal data class WindowDescriptor(val id:Int,val type:Int,val bounds:String)
internal enum class PaneRole { UNKNOWN }
internal enum class WindowCaptureStatus { CAPTURED, EXCLUDED_NON_TARGET, ROOT_UNAVAILABLE, FAILED, DUPLICATE }
internal enum class TargetIdentityCategory { CHATGPT, DEEPSEEK, KNOWN_NON_TARGET, UNKNOWN }
internal enum class ChatGptPresence { OBSERVED, NOT_OBSERVED_IN_RETURNED_DEFAULT_DISPLAY_SNAPSHOT, UNKNOWN }
internal enum class EnumerationState { NONEMPTY_SNAPSHOT, EMPTY_SNAPSHOT, UNAVAILABLE, FAILED }

internal fun identityCategory(packageName:String?):TargetIdentityCategory = when(packageName) {
 "com.openai.chatgpt" -> TargetIdentityCategory.CHATGPT
 "com.deepseek.chat" -> TargetIdentityCategory.DEEPSEEK
 null, "" -> TargetIdentityCategory.UNKNOWN
 else -> TargetIdentityCategory.KNOWN_NON_TARGET
}

internal fun assessChatGptPresence(state:EnumerationState,categories:List<TargetIdentityCategory>):ChatGptPresence {
 if(state!=EnumerationState.NONEMPTY_SNAPSHOT || categories.isEmpty() || categories.any{it==TargetIdentityCategory.UNKNOWN}) return ChatGptPresence.UNKNOWN
 return if(categories.any{it==TargetIdentityCategory.CHATGPT}) ChatGptPresence.OBSERVED
 else ChatGptPresence.NOT_OBSERVED_IN_RETURNED_DEFAULT_DISPLAY_SNAPSHOT
}

internal data class WindowCaptureRecord(val windowId:Int,val windowType:Int,val bounds:String,val packageName:String?,val status:WindowCaptureStatus,val dump:String?=null,val treeSummary:TreeTraversalSummary?=null,val paneRole:PaneRole=PaneRole.UNKNOWN) {
 val identityCategory:TargetIdentityCategory get()=identityCategory(packageName)
}
internal enum class CoverageStatus { WINDOWS_CAPTURED_PANE_UNVERIFIED, PARTIAL, UNAVAILABLE, FAILED }
internal data class MultiWindowCaptureResult(
 val status:CoverageStatus,
 val discoveredWindows:Int,
 val uniqueWindows:Int,
 val targetWindows:Int,
 val capturedWindows:Int,
 val records:List<WindowCaptureRecord>,
 val retryRequired:Boolean,
 val enumerationState:EnumerationState,
 val chatgptPresence:ChatGptPresence,
 val qualifiedPaneCount:Int=0,
 val triggerPackage:String?=null,
 val triggerEventType:Int?=null,
 val triggerWindowId:Int?=null,
 val triggerSnapshotMismatch:Boolean=false
) {
 val capturedTargetWindowCount:Int get()=capturedWindows
 val completeTreeCount:Int get()=records.count{it.treeSummary?.status==TraversalStatus.COMPLETE}
 val truncatedTreeCount:Int get()=records.count{it.treeSummary?.status==TraversalStatus.TRUNCATED}
 val failedTreeCount:Int get()=records.count{it.treeSummary?.status==TraversalStatus.FAILED || (it.status==WindowCaptureStatus.FAILED && it.packageName!=null)}
}

/** Same acquired root supplies package identity and dump; semantic pane role is never inferred. */
internal object MultiWindowCaptureOrchestrator {
 fun <R:Any> capture(
  windows:List<WindowDescriptor>?,
  targets:Set<String>,
  minimumTargetWindowsForUnverifiedCapture:Int=2,
  acquireRoot:(WindowDescriptor)->R?,
  packageName:(R)->String?,
  dump:(String,R)->TreeDumpResult,
  recycle:(R)->Unit,
  triggerPackage:String?=null,
  triggerEventType:Int?=null,
  triggerWindowId:Int?=null,
  enumerationFailure:Boolean=false
 ):MultiWindowCaptureResult {
  require(minimumTargetWindowsForUnverifiedCapture>0)
  val state=when {
   enumerationFailure -> EnumerationState.FAILED
   windows==null -> EnumerationState.UNAVAILABLE
   windows.isEmpty() -> EnumerationState.EMPTY_SNAPSHOT
   else -> EnumerationState.NONEMPTY_SNAPSHOT
  }
  if(state!=EnumerationState.NONEMPTY_SNAPSHOT) return MultiWindowCaptureResult(
   CoverageStatus.UNAVAILABLE,windows?.size?:0,0,0,0,emptyList(),true,state,ChatGptPresence.UNKNOWN,0,
   triggerPackage,triggerEventType,triggerWindowId
  )
  val seen=mutableSetOf<Int>()
  val records=mutableListOf<WindowCaptureRecord>()
  var target=0
  var captured=0
  var unknownIdentity=false
  windows!!.forEach { window ->
   if(!seen.add(window.id)) {
    unknownIdentity=true
    records+=WindowCaptureRecord(window.id,window.type,window.bounds,null,WindowCaptureStatus.DUPLICATE)
    return@forEach
   }
   val root=try { acquireRoot(window) } catch (_:Exception) { null }
   if(root==null) {
    unknownIdentity=true
    records+=WindowCaptureRecord(window.id,window.type,window.bounds,null,WindowCaptureStatus.ROOT_UNAVAILABLE)
    return@forEach
   }
   try {
    val pkg=try { packageName(root) } catch (_:Exception) { null }
    if(pkg.isNullOrBlank()) {
     unknownIdentity=true
     records+=WindowCaptureRecord(window.id,window.type,window.bounds,null,WindowCaptureStatus.ROOT_UNAVAILABLE)
    } else if(pkg !in targets) {
     records+=WindowCaptureRecord(window.id,window.type,window.bounds,pkg,WindowCaptureStatus.EXCLUDED_NON_TARGET)
    } else {
     target++
     try {
      val tree=dump(pkg,root)
      records+=WindowCaptureRecord(window.id,window.type,window.bounds,pkg,WindowCaptureStatus.CAPTURED,tree.text,tree.summary)
      captured++
     } catch (_:Exception) {
      records+=WindowCaptureRecord(window.id,window.type,window.bounds,pkg,WindowCaptureStatus.FAILED,treeSummary=TreeTraversalSummary(TraversalStatus.FAILED,0,0,emptySet(),"DumpException"))
     }
    }
   } finally {
    try { recycle(root) } catch (_:Exception) { }
   }
  }
  val categories=records.map{it.identityCategory}
  val presence=assessChatGptPresence(state,categories)
  val triggerSnapshotMismatch = triggerPackage!=null && triggerPackage in targets && records.none { it.packageName==triggerPackage }
  val retryRequired=unknownIdentity || target==0 || triggerSnapshotMismatch
  val status=when {
   retryRequired -> CoverageStatus.UNAVAILABLE
   captured==target && target>=minimumTargetWindowsForUnverifiedCapture -> CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED
   captured>0 -> CoverageStatus.PARTIAL
   else -> CoverageStatus.FAILED
  }
  return MultiWindowCaptureResult(status,windows.size,seen.size,target,captured,records,retryRequired,state,presence,0,
   triggerPackage,triggerEventType,triggerWindowId,triggerSnapshotMismatch)
 }
}
internal class CaptureSessionState {
 var armed=false; private set
 var retainedOutput:String?=null; private set
 var status=CaptureStatus.IDLE; private set
 fun arm(){armed=true;retainedOutput=null;status=CaptureStatus.ARMED}
 fun beginAttempt()=armed
 fun finish(output:String?,targetWindowsCaptured:Boolean){if(armed){armed=false;retainedOutput=output;status=if(targetWindowsCaptured)CaptureStatus.CAPTURED_PANE_UNVERIFIED else CaptureStatus.PARTIAL_COVERAGE}}
 fun fail(){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_CAPTURE}
 fun rootFailure(terminal:Boolean){status=if(terminal)CaptureStatus.FAILED_ROOT_VALIDATION else CaptureStatus.WAITING_FOR_ROOT;if(terminal)armed=false}
 fun interrupt(){if(armed){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_SERVICE_INTERRUPTED}}
 fun destroy(){if(armed){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_SERVICE_STOPPED}}
}

internal class CaptureAttemptController(maxAttempts:Int=5) {
 private val retry=RootRetryPolicy(maxAttempts)
 val session=CaptureSessionState()
 val attemptCount:Int get()=retry.attemptCount
 fun arm(){retry.reset();session.arm()}
 fun record(result:MultiWindowCaptureResult,render:(MultiWindowCaptureResult)->String):CaptureStatus {
  if(result.retryRequired) {
   val terminal=retry.recordFailure()
   if(!terminal) { session.rootFailure(false);return session.status }
   if(result.capturedWindows>0 && !result.triggerSnapshotMismatch) {
    val finalAttempt=result.copy(status=CoverageStatus.PARTIAL,retryRequired=false)
    session.finish(render(finalAttempt),false)
    return session.status
   }
   session.rootFailure(true)
   return session.status
  }
  when(result.status) {
   CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED -> session.finish(render(result),true)
   CoverageStatus.PARTIAL -> session.finish(render(result),false)
   CoverageStatus.FAILED -> session.fail()
   CoverageStatus.UNAVAILABLE -> {
    val terminal=retry.recordFailure()
    session.rootFailure(terminal)
   }
  }
  return session.status
 }
 fun interrupt(){retry.reset();session.interrupt()}
 fun destroy(){session.destroy()}
}
internal object CaptureResourceCleanup {
 fun <T> recycleAll(resources:Iterable<T>,recycle:(T)->Unit) {
  resources.forEach { resource -> try { recycle(resource) } catch (_:Exception) { } }
 }
}
