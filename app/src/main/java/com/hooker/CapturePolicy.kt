package com.hooker

internal enum class CaptureStatus { IDLE, ARMED, WAITING_FOR_ROOT, CAPTURED, PARTIAL_COVERAGE, FAILED_ROOT_VALIDATION, FAILED_CAPTURE, FAILED_SERVICE_INTERRUPTED, FAILED_SERVICE_STOPPED }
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
internal data class WindowDescriptor(val id:Int,val type:Int,val bounds:String,val packageName:String?)
internal enum class WindowCaptureStatus { CAPTURED, EXCLUDED_NON_TARGET, ROOT_UNAVAILABLE, FAILED, DUPLICATE }
internal data class WindowCaptureRecord(val windowId:Int,val windowType:Int,val bounds:String,val packageName:String?,val status:WindowCaptureStatus,val dump:String?=null)
internal enum class CoverageStatus { COMPLETE, PARTIAL, UNAVAILABLE, FAILED }
internal data class MultiWindowCaptureResult(val status:CoverageStatus,val discoveredWindows:Int,val uniqueWindows:Int,val targetWindows:Int,val capturedWindows:Int,val records:List<WindowCaptureRecord>)
internal object MultiWindowCaptureCoordinator {
 fun capture(windows:List<WindowDescriptor>?,targets:Set<String>,minimumTargetWindowsForCompleteCoverage:Int=2,root:(WindowDescriptor)->String?,dump:(WindowDescriptor)->String):MultiWindowCaptureResult {
  require(minimumTargetWindowsForCompleteCoverage>0)
  if(windows.isNullOrEmpty()) return MultiWindowCaptureResult(CoverageStatus.UNAVAILABLE,0,0,0,0,emptyList())
  val seen=mutableSetOf<Int>(); val records=mutableListOf<WindowCaptureRecord>(); var target=0; var captured=0
  windows.forEach { w ->
   if(!seen.add(w.id)){records+=WindowCaptureRecord(w.id,w.type,w.bounds,w.packageName,WindowCaptureStatus.DUPLICATE);return@forEach}
   val pkg=try{root(w)}catch(_:Exception){records+=WindowCaptureRecord(w.id,w.type,w.bounds,w.packageName,WindowCaptureStatus.FAILED);return@forEach}
   if(pkg.isNullOrBlank()){records+=WindowCaptureRecord(w.id,w.type,w.bounds,w.packageName,WindowCaptureStatus.ROOT_UNAVAILABLE);return@forEach}
   if(pkg !in targets){records+=WindowCaptureRecord(w.id,w.type,w.bounds,pkg,WindowCaptureStatus.EXCLUDED_NON_TARGET);return@forEach}
   target++
   try{records+=WindowCaptureRecord(w.id,w.type,w.bounds,pkg,WindowCaptureStatus.CAPTURED,dump(w));captured++}
   catch(_:Exception){records+=WindowCaptureRecord(w.id,w.type,w.bounds,pkg,WindowCaptureStatus.FAILED)}
  }
  val status=when {target==0->CoverageStatus.FAILED;captured==0->CoverageStatus.FAILED;captured==target&&target>=minimumTargetWindowsForCompleteCoverage&&records.none{it.status==WindowCaptureStatus.FAILED||it.status==WindowCaptureStatus.ROOT_UNAVAILABLE}->CoverageStatus.COMPLETE;else->CoverageStatus.PARTIAL}
  return MultiWindowCaptureResult(status,windows.size,seen.size,target,captured,records)
 }
}
internal class CaptureSessionState {
 var armed=false; private set
 var retainedOutput:String?=null; private set
 var status=CaptureStatus.IDLE; private set
 fun arm(){armed=true;retainedOutput=null;status=CaptureStatus.ARMED}
 fun beginAttempt()=armed
 fun finish(output:String?,complete:Boolean){if(armed){armed=false;retainedOutput=output;status=if(complete)CaptureStatus.CAPTURED else CaptureStatus.PARTIAL_COVERAGE}}
 fun fail(){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_CAPTURE}
 fun rootFailure(terminal:Boolean){status=if(terminal)CaptureStatus.FAILED_ROOT_VALIDATION else CaptureStatus.WAITING_FOR_ROOT;if(terminal)armed=false}
 fun interrupt(){if(armed){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_SERVICE_INTERRUPTED}}
 fun destroy(){if(armed){armed=false;retainedOutput=null;status=CaptureStatus.FAILED_SERVICE_STOPPED}}
}

internal object CaptureResourceCleanup {
 fun <T> recycleAll(resources:Iterable<T>,recycle:(T)->Unit) {
  resources.forEach { resource -> try { recycle(resource) } catch (_:Exception) { } }
 }
}
