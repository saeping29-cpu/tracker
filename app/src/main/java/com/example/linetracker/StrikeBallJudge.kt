package com.example.linetracker

import kotlin.math.hypot

class StrikeBallJudge {
    enum class Decision { UNKNOWN, TRACKING, STRIKE, BALL }
    var decision=Decision.UNKNOWN; private set
    var touchedZone=false; private set
    private var confirmedFrames=0
    fun start() { decision=Decision.TRACKING; touchedZone=false; confirmedFrames=0 }
    fun observe(p:BallTracker.Point,w:Int,h:Int,z:IntArray,verified:Boolean) {
        if(!verified || z.size<4) return
        if(decision!=Decision.TRACKING) start()
        confirmedFrames++
        val l=minOf(z[0],z[2])*w/100f; val r=maxOf(z[0],z[2])*w/100f
        val t=minOf(z[1],z[3])*h/100f; val b=maxOf(z[1],z[3])*h/100f
        if(hypot(p.x-p.x.coerceIn(l,r),p.y-p.y.coerceIn(t,b))<=p.radius) touchedZone=true
    }
    fun finish():Decision { decision=if(confirmedFrames<2) Decision.UNKNOWN else if(touchedZone) Decision.STRIKE else Decision.BALL; return decision }
    fun reset(){ decision=Decision.UNKNOWN; touchedZone=false; confirmedFrames=0 }
}
