package com.example.linetracker

/** Independent constant-acceleration Kalman filters; time in milliseconds. */
class MotionKalman {
    private class Axis {
        var x=0f; var v=0f; var accel=0f
        private var covariance=Array(3) { FloatArray(3) }
        fun reset(x0:Float,v0:Float) {
            x=x0; v=v0; accel=0f
            covariance=Array(3) { FloatArray(3) }
            covariance[0][0]=9f; covariance[1][1]=.04f; covariance[2][2]=.000004f
        }
        fun update(z:Float,t:Float) {
            val dt=t.coerceIn(1f,120f)
            val f=arrayOf(floatArrayOf(1f,dt,.5f*dt*dt),floatArrayOf(0f,1f,dt),floatArrayOf(0f,0f,1f))
            val predictedX=x+v*dt+.5f*accel*dt*dt
            val predictedV=v+accel*dt
            val p=Array(3) { FloatArray(3) }
            for(i in 0..2) for(j in 0..2) for(k in 0..2) for(l in 0..2)
                p[i][j]+=f[i][k]*covariance[k][l]*f[j][l]
            val noise=floatArrayOf(dt*dt*dt/6f,dt*dt/2f,dt)
            for(i in 0..2) for(j in 0..2) p[i][j]+=2e-9f*noise[i]*noise[j]
            val innovation=(p[0][0]+2.25f).coerceAtLeast(.001f)
            val residual=z-predictedX
            val gain=FloatArray(3) { p[it][0]/innovation }
            x=predictedX+gain[0]*residual
            v=predictedV+gain[1]*residual
            accel=(accel+gain[2]*residual).coerceIn(-.04f,.04f)
            for(i in 0..2) for(j in 0..2) covariance[i][j]=p[i][j]-gain[i]*p[0][j]
        }
    }
    private val x=Axis(); private val y=Axis()
    val vx get()=x.v; val vy get()=y.v
    val ax get()=x.accel; val ay get()=y.accel
    fun reset(px:Float,py:Float,vx:Float,vy:Float) { x.reset(px,vx); y.reset(py,vy) }
    fun update(px:Float,py:Float,dt:Float) { x.update(px,dt); y.update(py,dt) }
}
