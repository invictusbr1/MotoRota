import btools.router.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Varias rotas com o motor do app + areas/trechos/zonas de risco. args: segDir perfil riscos.txt rotas.txt saidaDir */
public class RouteBatch {
  public static void main(String[] a) throws Exception {
    List<String> risk = Files.readAllLines(Paths.get(a[2]));
    for (String line : Files.readAllLines(Paths.get(a[3]))) {
      if (line.isBlank()) continue;
      String[] f = line.split(";"); // nome;lonlats
      for (int modo = 0; modo < 3; modo++) {
        RoutingEngine e = null; RoutingContext rc = null;
        boolean longe = false;
        for (double scale : new double[]{1.0, 1.0, 0.85, 0.0}) { // mesmas tentativas do app
          RoutingParamCollector c = new RoutingParamCollector();
          List<OsmNodeNamed> wps = c.getWayPointList(f[1]);
          rc = new RoutingContext();
          rc.localFunction = new File(a[1]).getAbsolutePath();
          rc.memoryclass = 512;
          Map<String, String> p = new HashMap<>();
          p.put("profile:modo", "" + modo); if (longe) p.put("profile:waypointCatchingRange", "3000");
          StringBuilder nogos = new StringBuilder(), polys = new StringBuilder();
          double mf = (modo == 0 ? 1.6 : modo == 1 ? 1.0 : 0.0) * scale;
          CorridorIndex ix = new CorridorIndex(35.0);
          for (String r : risk) {
            String[] t = r.split(";");
            if (t[0].equals("K")) nogos.append(nogos.length() > 0 ? "|" : "").append(t[2] + "," + t[1] + "," + t[3] + "," + (modo == 0 ? 8 : modo == 1 ? 6 : 4));
            else if (t[0].equals("G")) polys.append(polys.length() > 0 ? "|" : "").append(t[1] + "," + (modo == 0 ? 8 : modo == 1 ? 6 : 4));
            else if (t[0].equals("Z")) ix.addArea(d(t[2]), d(t[3]), d(t[4]), (t[1].equals("D") ? 4.0 : 1.0) * mf, t[1].equals("D"));
            else if (t[0].equals("C")) { if (mf > 0) ix.addCell(d(t[1]), d(t[2]), d(t[3]) * mf); }
            else {
              String[] pts = t[3].split(" ");
              double[] la = new double[pts.length], lo = new double[pts.length];
              for (int i = 0; i < pts.length; i++) { String[] q = pts[i].split(","); la[i] = d(q[0]); lo[i] = d(q[1]); }
              ix.addLine(la, lo, d(t[1]) * mf); ix.addRegion(la, lo, 1500.0, d(t[2]) * mf);
            }
          }
          if (nogos.length() > 0) p.put("nogos", nogos.toString()); if (polys.length() > 0) p.put("polygons", polys.toString());
          if (mf > 0) rc.corridors = ix;
          c.setParams(rc, wps, p);
          e = new RoutingEngine(null, null, new File(a[0]), wps, rc);
          e.quite = true;
          long t0 = System.currentTimeMillis(); e.doRun(300000);
          System.out.println("BUSCA tempo " + f[0] + " modo " + modo + " " + (System.currentTimeMillis() - t0) + " ms " + (e.getErrorMessage() == null ? "" : e.getErrorMessage()));
          if (e.getErrorMessage() != null && e.getErrorMessage().contains("not mapped") && !longe) { longe = true; continue; }
          if (e.getErrorMessage() == null || !e.getErrorMessage().contains("re-tracking")) break;
          System.err.println(f[0] + " modo " + modo + " escala " + scale + ": " + e.getErrorMessage());
        }
        if (e.getErrorMessage() != null) { System.err.println(f[0] + " " + modo + " ERRO " + e.getErrorMessage()); continue; }
        Files.writeString(Paths.get(a[4], f[0] + "_" + modo + ".json"), new FormatJson(rc).format(e.getFoundTrack()));
      }
    }
  }
  static double d(String s) { return Double.parseDouble(s); }
}
