package dev.flyandshock;

import java.util.HashSet;
import java.util.Random;

final class ClearPlanTest {
    static void verify() {
        verifySphere(new ClearPlan(0.5,160.5,768.5));
        verifySphere(new ClearPlan(0,64,0));
        verifySphere(new ClearPlan(-19.772,-62.45,-100.34));
        verifySphere(new ClearPlan(33.5,318.25,17.75));
        // Compare the entire relight footprint including neighbors outside the section.
        Random random = new Random(192);
        for (int trial=0; trial<64; trial++) {
            SectionMask mask = new SectionMask();
            boolean[] selected = new boolean[4096], oldLight = new boolean[5832], newLight = new boolean[5832];
            for (int i=0; i<4096; i++) if (random.nextInt(64) <= trial) {
                selected[i] = true;
                mask.add(i&15,i>>8,(i>>4)&15);
                mark(oldLight,i);
            }
            long[] words = mask.pack();
            for (int i=0; i<4096; i++) {
                if (((words[i>>6] & (1L << (i&63)))!=0) != selected[i]) throw new AssertionError("delta");
            }
            for (int y=-1; y<=16; y++) for (int z=-1; z<=16; z++) {
                int bits = mask.lightNodes(y,z);
                if ((bits >>> 18) != 0) throw new AssertionError("light halo");
                for (; bits!=0; bits &= bits-1) {
                    int index = Integer.numberOfTrailingZeros(bits) + 18*(z+1) + 324*(y+1);
                    newLight[index] = true;
                }
            }
            for (int i=0; i<5832; i++) {
                int x=i%18, y=i/324, z=(i/18)%18;
                boolean enclosed = x>1 && x<16 && y>1 && y<16 && z>1 && z<16;
                if (enclosed) {
                    int j = (x-1) + 16*(z-1) + 256*(y-1);
                    enclosed = selected[j] && selected[j+1] && selected[j-1]
                            && selected[j+16] && selected[j-16] && selected[j+256] && selected[j-256];
                }
                boolean lit = (mask.surfaceNodes(y-1,z-1) & (1<<x)) != 0;
                if (lit != (oldLight[i] && !enclosed)) throw new AssertionError("surface light coverage");
            }
            if (!java.util.Arrays.equals(oldLight,newLight)) throw new AssertionError("relight footprint");
        }
        System.out.println("ClearPlan: 4 spheres, 64 light footprints and network masks passed");
    }

    private static void mark(boolean[] cells,int i) {
        int center = (i&15)+1 + 18*(((i>>4)&15)+1) + 324*((i>>8)+1);
        cells[center]=cells[center-1]=cells[center+1]=true;
        cells[center-18]=cells[center+18]=cells[center-324]=cells[center+324]=true;
    }

    private static void verifySphere(ClearPlan plan) {
        var tiles = plan.tiles(-64,320);
        if (tiles.size()!=new HashSet<>(tiles).size()) throw new AssertionError("duplicate section");
        long actual=0, expected=0;
        for (var tile:tiles) {
            if (tile.y() < -64 || tile.y()>=320) throw new AssertionError("build height");
            boolean full = plan.full(tile);
            for (int row=0;row<256;row++) {
                int y=tile.y()+(row>>4), z=tile.z()+(row&15);
                int bits=full ? 65535 : plan.mask(tile.x(),y,z,false);
                actual+=Integer.bitCount(bits);
                for (; bits!=0; bits &= bits-1) {
                    int x=tile.x()+Integer.numberOfTrailingZeros(bits);
                    double a=x+0.5-plan.x(),b=y+0.5-plan.y(),c=z+0.5-plan.z();
                    if (a*a+b*b+c*c>16384 || full && !plan.interior(x,y,z)) throw new AssertionError("outside");
                }
            }
        }
        for (int y=-64;y<320;y++) for (int z=(int)plan.z()-130;z<=(int)plan.z()+130;z++)
            for (int x=(int)plan.x()-130;x<=(int)plan.x()+130;x++) {
                double a=x+0.5-plan.x(),b=y+0.5-plan.y(),c=z+0.5-plan.z();
                if (a*a+b*b+c*c<=16384) expected++;
            }
        if (actual!=expected) throw new AssertionError("sphere "+actual+" of "+expected);
    }
}
