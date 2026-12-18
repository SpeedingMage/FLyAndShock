package dev.flyandshock;

public class CylinderTest {
    public static void main(String[] args) {
        check(0,0,0,1,0,0,1);
        check(-0.01,0,0,1,0,0,0);
        check(512,24,0,1,0,0,1);
        check(512.001,0,0,1,0,0,0);
        check(100,24.001,0,1,0,0,0);
        check(0,-512,0,0,-1,0,1);
        double u = 1 / Math.sqrt(3);
        for (int i = 0; i <= 512; i++) {
            check(i*u,i*u,i*u,u,u,u,1);
            check(0,24,-i,0,0,-1,1);
        }
        damage(100, 24, 1500);
        damage(100, 36, 1125);
        damage(100, 48, 750);
        damage(100, 72, 0);
        damage(100, 73, 0);
        damage(515, 28, 1500 * (1-5.0/48));
        damage(-24, 0, 750);
        if (Cylinder.burnSeconds(1) != 15 || Cylinder.burnSeconds(0.5) != 8 || Cylinder.burnSeconds(0) != 0)
            throw new AssertionError("burn duration");
        // Permission is intentionally absent. Only active flight can own jump.
        for (int flags=0; flags<32; flags++) {
            boolean start = Controls.start((flags&1)!=0, (flags&2)!=0, (flags&4)!=0,
                    (flags&8)!=0, (flags&16)!=0);
            if (start != (flags==1)) throw new AssertionError("jump ownership " + flags);
        }
        if (Controls.modFlight(true,false) || Controls.modFlight(false,true)
                || !Controls.modFlight(false,false)) throw new AssertionError("native flight priority");
        System.out.println("32 jump input combinations and native flight priority passed");
        PulsePlanTest.verify();
        ClearPlanTest.verify();
        var shell = new ShellCursor();
        var visited = new java.util.BitSet();
        while (shell.shell <= 39) {
            int slot = ((shell.x+39)*79+shell.y+39)*79+shell.z+39;
            if (visited.get(slot) || Math.max(Math.abs(shell.x),Math.max(Math.abs(shell.y),Math.abs(shell.z))) != shell.shell)
                throw new AssertionError("bad or repeated position");
            visited.set(slot);
            shell.advance();
        }
        if (visited.cardinality() != 79*79*79) throw new AssertionError("incomplete explosion traversal");
        System.out.println("Unique impact positions: " + visited.cardinality());
        Controls controls = new Controls();
        for (int i=0; i<65; i++)
            if (controls.fire(i, true) != (i%10 == 0)) throw new AssertionError("repeat " + i);
        if (controls.cancel(1,false,true) || controls.cancel(2,true,true) || controls.cancel(3,true,false)
                || !controls.cancel(9,true,true) || controls.cancel(10,true,true) || controls.cancel(18,true,true))
            throw new AssertionError("double tap");
        double[] speeds = {0, 1.10, 1.425, 1.75, 3.20, 100};
        double[] powers = {0, 0, 20, 40, 160, 240};
        double[] radii = {0, 0, 3.25, 6.5, 26, 39};
        for (int i=0; i<speeds.length; i++) {
            double power = ShockCurve.power(speeds[i]);
            if (Math.abs(power-powers[i]) > 1e-6 || Math.abs(ShockCurve.radius(power)-radii[i]) > 1e-6)
                throw new AssertionError("speed=" + speeds[i]);
        }
        if (ShockCurve.accelerate(100) <= 100) throw new AssertionError("unexpected speed cap");
        System.out.println("1032 cylinder, 7 blast and 7 flight checks plus repeat, double tap and burn checks passed");
    }

    static void damage(double t, double r, double expected) {
        double d = Cylinder.MAX_DAMAGE * Cylinder.falloff(t, r);
        if (Math.abs(d - expected) > 1e-6) throw new AssertionError("damage " + d);
    }

    static void check(double x,double y,double z,double dx,double dy,double dz,int expected) {
        int n = 0;
        for (int s=0; s<Cylinder.LENGTH; s+=Cylinder.STEP)
            if (Cylinder.contains(x,y,z,dx,dy,dz,s)) n++;
        if (n != expected) throw new AssertionError(x + "," + y + "," + z + " hits=" + n);
    }
}
