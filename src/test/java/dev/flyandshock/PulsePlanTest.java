package dev.flyandshock;

import java.util.HashSet;
import java.util.Random;

final class PulsePlanTest {
    static void verify() {
        var random = new Random(703);
        long checked = 0;
        for (int i=0;i<40;i++) {
            double dx=random.nextGaussian(), dy=random.nextGaussian(), dz=random.nextGaussian();
            if (i<6) {
                dx=i/2==0?1:0; dy=i/2==1?1:0; dz=i/2==2?1:0;
                if (i%2==1) { dx=-dx; dy=-dy; dz=-dz; }
            }
            double len=Math.sqrt(dx*dx+dy*dy+dz*dz);
            var p=new PulsePlan(i<6?0.5:random.nextDouble()*60-30, i<6?160.5:random.nextDouble()*384-64,
                    i<6?0.5:random.nextDouble()*60-30,dx/len,dy/len,dz/len);
            var list=p.tiles(-64,320);
            var tiles=new HashSet<>(list);
            if (tiles.size()!=list.size()) throw new AssertionError("overlapping sections");
            for (var tile:list) {
                if (tile.y() < -64 || tile.y() >=320) throw new AssertionError("height");
                for(int row=0;row<256;row++) {
                    int y=tile.y()+(row>>4), z=tile.z()+(row&15);
                    int full=p.mask(tile.x(),y,z,false);
                    if (p.full(tile) && full!=65535) throw new AssertionError("full section");
                    int pilot=p.nearAxis(tile) ? p.mask(tile.x(),y,z,true) : 0;
                    if ((pilot & ~full)!=0) throw new AssertionError("pilot outside");
                    int rest=full & ~pilot;
                    for(int x=0;x<16;x++) {
                        int bit=1<<x;
                        boolean selected=((pilot|rest) & bit)!=0;
                        double a=tile.x()+x+0.5-p.ox(), b=y+0.5-p.oy(), c=z+0.5-p.oz();
                        double t=a*p.dx()+b*p.dy()+c*p.dz();
                        boolean central=t>=-1e-9 && t<=Cylinder.LENGTH+1e-9 &&
                                a*a+b*b+c*c-t*t<=PulsePlan.PILOT_RADIUS*PulsePlan.PILOT_RADIUS+1e-8;
                        if (central!=((pilot & bit)!=0)) throw new AssertionError("pilot clipping");
                        if(selected!=p.contains(tile.x()+x,y,z)) throw new AssertionError("row clipping");
                        checked++;
                    }
                }
            }
            // Generate points independently of section selection to catch missing tiles.
            for (int n=0;n<30000;n++) {
                double t=random.nextDouble()*512;
                int x=(int)Math.floor(p.ox()+t*p.dx()+random.nextDouble()*48-24);
                int y=(int)Math.floor(p.oy()+t*p.dy()+random.nextDouble()*48-24);
                int z=(int)Math.floor(p.oz()+t*p.dz()+random.nextDouble()*48-24);
                if(y< -64 || y>=320) continue;
                double a=x+0.5-p.ox(),b=y+0.5-p.oy(),c=z+0.5-p.oz();
                double axial=a*p.dx()+b*p.dy()+c*p.dz();
                if(axial<0 || axial>512) continue;
                double u=a-p.dx()*axial,v=b-p.dy()*axial,w=c-p.dz()*axial;
                if(u*u+v*v+w*w<=576 && !tiles.contains(new PulsePlan.Tile(x&~15,y&~15,z&~15)))
                    throw new AssertionError("missing section");
            }
        }
        System.out.println("PulsePlan: 40 trajectories, "+checked+" row positions and 1200000 section samples");
    }
}
