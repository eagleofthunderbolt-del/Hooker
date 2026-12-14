package com.hooker

import org.junit.Assert.*
import org.junit.Test

class CaptureResourceCleanupTest {
 @Test fun recyclesEveryAcquiredWindowEvenWhenOneRecycleThrows(){
  val recycled=mutableListOf<Int>()
  CaptureResourceCleanup.recycleAll(listOf(1,2,3)){if(it==2)error("recycle failure") else recycled+=it}
  assertEquals(listOf(1,3),recycled)
 }
}
