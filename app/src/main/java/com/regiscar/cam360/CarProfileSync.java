package com.regiscar.cam360;

import android.graphics.Color;
import android.os.Environment;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Syncs the active car model from RegisCar Launcher's Garage (/sdcard/RegisCar/selected_car.json)
 * and maps every model to its 3D body silhouette (Hatch, SUV, Sedan, Pickup, GT) and metallic paint color.
 */
public class CarProfileSync {
    public static final int BODY_HATCH = 0;
    public static final int BODY_SUV = 1;
    public static final int BODY_SEDAN = 2;
    public static final int BODY_PICKUP = 3;
    public static final int BODY_COUPE = 4;

    public static class Car3DProfile {
        public final String id;
        public final String name;
        public final String subtitle;
        public final int bodyType;
        public final int paintColor;
        public final String paintColorId;

        public Car3DProfile(String id, String name, String subtitle, int bodyType, int paintColor, String paintColorId) {
            this.id = id;
            this.name = name;
            this.subtitle = subtitle;
            this.bodyType = bodyType;
            this.paintColor = paintColor;
            this.paintColorId = (paintColorId == null || paintColorId.isEmpty())
                    ? RealisticCarRecolorer.COLOR_ORIGINAL : paintColorId;
        }

        public Car3DProfile withPaintColorId(String newColorId) {
            String cid = (newColorId == null || newColorId.isEmpty())
                    ? RealisticCarRecolorer.COLOR_ORIGINAL : newColorId;
            int rgb = RealisticCarRecolorer.COLOR_ORIGINAL.equalsIgnoreCase(cid)
                    ? inferPaintColor(((id != null ? id : "") + " " + (name != null ? name : "") + " " + (subtitle != null ? subtitle : "")).toLowerCase(Locale.US))
                    : RealisticCarRecolorer.getColorById(cid).swatchColor;
            return new Car3DProfile(id, name, subtitle, bodyType, rgb, cid);
        }

        public String getBodyLabel() {
            switch (bodyType) {
                case BODY_SUV: return "SUV";
                case BODY_SEDAN: return "Sedan";
                case BODY_PICKUP: return "Picape";
                case BODY_COUPE: return "Esportivo GT";
                default: return "Hatchback";
            }
        }
    }

    public static File getSyncFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "selected_car.json");
    }

    public static Car3DProfile loadActiveCarProfile() {
        try {
            File f = getSyncFile();
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject o = new JSONObject(sb.toString());
                String id = o.optString("id", "honda_fit_2007_prata");
                String name = o.optString("name", "Honda Fit 2007 Prata");
                String sub = o.optString("subtitle", "Hatchback • Prata Metálico");
                String paintColorId = o.optString("paintColor", "");
                return fromMetadata(id, name, sub, paintColorId);
            }
        } catch (Exception ignored) {}
        return getAllBuiltInProfiles().get(0); // Default: Honda Fit 2007 Prata
    }

    public static void saveActiveCarProfile(Car3DProfile p) {
        if (p == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("id", p.id);
            o.put("name", p.name);
            o.put("subtitle", p.subtitle);
            o.put("paintColor", p.paintColorId);
            FileOutputStream fos = new FileOutputStream(getSyncFile());
            fos.write(o.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }

    public static Car3DProfile fromMetadata(String id, String name, String subtitle) {
        return fromMetadata(id, name, subtitle, "");
    }

    public static Car3DProfile fromMetadata(String id, String name, String subtitle, String explicitColorId) {
        String all = ((id != null ? id : "") + " " + (name != null ? name : "") + " " + (subtitle != null ? subtitle : "")).toLowerCase(Locale.US);
        int body = inferBodyType(all);
        String resolvedColorId = (explicitColorId != null && !explicitColorId.trim().isEmpty())
                ? explicitColorId.trim().toLowerCase(Locale.US)
                : inferPaintColorId(all);
        int color;
        if (!RealisticCarRecolorer.COLOR_ORIGINAL.equalsIgnoreCase(resolvedColorId)) {
            color = RealisticCarRecolorer.getColorById(resolvedColorId).swatchColor;
        } else {
            color = inferPaintColor(all);
        }
        return new Car3DProfile(id, name, subtitle, body, color, resolvedColorId);
    }

    private static String inferPaintColorId(String s) {
        if (s.contains("grafite")) return "grafite";
        return RealisticCarRecolorer.COLOR_ORIGINAL;
    }

    private static int inferBodyType(String s) {
        if (s.contains("picape") || s.contains("strada") || s.contains("saveiro") || s.contains("hilux")
                || s.contains("toro") || s.contains("s10") || s.contains("ranger") || s.contains("rampage") || s.contains("montana")) {
            return BODY_PICKUP;
        }
        if (s.contains("gt") || s.contains("esportivo") && s.contains("coup") && !s.contains("suv")) {
            return BODY_COUPE;
        }
        if (s.contains("suv") || s.contains("hr-v") || s.contains("hrv") || s.contains("cr-v") || s.contains("crv")
                || s.contains("tera") || s.contains("t-cross") || s.contains("tcross") || s.contains("creta")
                || s.contains("tracker") || s.contains("yaris cross") || s.contains("compass") || s.contains("nivus")
                || s.contains("fastback") || s.contains("corolla cross") || s.contains("renegade") || s.contains("kicks")
                || s.contains("pulse") || s.contains("song plus") || s.contains("haval")) {
            return BODY_SUV;
        }
        if (s.contains("sedan") || s.contains("civic") || s.contains("onix plus") || s.contains("corolla")
                || s.contains("virtus") || s.contains("city") || s.contains("cronos") || s.contains("versa")) {
            return BODY_SEDAN;
        }
        return BODY_HATCH;
    }

    private static int inferPaintColor(String s) {
        if (s.contains("laranja") || s.contains("orange")) return Color.parseColor("#E35B18");
        if (s.contains("vermelho") || s.contains("red") || s.contains("vinho")) return Color.parseColor("#C91E28");
        if (s.contains("amalfi") || s.contains("azul claro")) return Color.parseColor("#4D94CC");
        if (s.contains("azul") || s.contains("blue")) return Color.parseColor("#1D5BB8");
        if (s.contains("verde") || s.contains("green")) return Color.parseColor("#2B8C59");
        if (s.contains("dourado") || s.contains("champagne") || s.contains("amarelo")) return Color.parseColor("#CBA765");
        if (s.contains("branco") || s.contains("white")) return Color.parseColor("#E8EDF2");
        if (s.contains("preto") || s.contains("black")) return Color.parseColor("#242A34");
        if (s.contains("cinza") || s.contains("grafite") || s.contains("grey") || s.contains("gray")) return Color.parseColor("#677180");
        return Color.parseColor("#BCC6D4"); // Prata metálico default
    }

    public static List<Car3DProfile> getAllBuiltInProfiles() {
        List<Car3DProfile> l = new ArrayList<Car3DProfile>();
        l.add(fromMetadata("honda_fit_2007_prata", "Honda Fit 2007 Prata", "Hatchback • 1ª Geração • Prata Metálico", "original"));
        l.add(fromMetadata("honda_fit_2007_grafite", "Honda Fit 2007 Grafite", "Hatchback • 1ª Geração • Cinza Grafite Metálico", "grafite"));
        l.add(fromMetadata("honda_hrv_2021_prata", "Honda HR-V 2021 Prata", "SUV Compacto • Prata Metálico"));
        l.add(fromMetadata("honda_hrv_2027_prata", "Honda HR-V 2027 Prata", "SUV Coupé • Prata Metálico"));
        l.add(fromMetadata("honda_crv_2015_prata", "Honda CR-V 2015 Prata", "SUV Médio • Prata Metálico"));
        l.add(fromMetadata("honda_civic_prata", "Honda Civic G10 Prata", "Sedan Esportivo • Prata Metálico"));
        l.add(fromMetadata("top01_fiat_strada", "#1 Fiat Strada — Vermelho", "Picape • Vermelho Montecarlo"));
        l.add(fromMetadata("top02_vw_polo", "#2 VW Polo — Azul", "Hatch • Azul Biscay"));
        l.add(fromMetadata("top03_vw_tera", "#3 VW Tera — Branco", "SUV Compacto • Branco Cristal"));
        l.add(fromMetadata("top04_fiat_argo", "#4 Fiat Argo — Cinza", "Hatch • Cinza Silverstone"));
        l.add(fromMetadata("top05_vw_tcross", "#5 VW T-Cross — Prata", "SUV • Prata Pyrit"));
        l.add(fromMetadata("top06_chevrolet_onix", "#6 Chevrolet Onix — Preto", "Hatch • Preto Ouro Negro"));
        l.add(fromMetadata("top07_byd_dolphin_mini", "#7 BYD Dolphin Mini — Verde", "Hatch Elétrico • Verde Sprout"));
        l.add(fromMetadata("top08_hyundai_hb20", "#8 Hyundai HB20 — Azul", "Hatch • Azul Sapphire"));
        l.add(fromMetadata("top09_hyundai_creta", "#9 Hyundai Creta — Branco", "SUV • Branco Atlas"));
        l.add(fromMetadata("top10_vw_saveiro", "#10 VW Saveiro — Prata", "Picape • Prata Sirius"));
        l.add(fromMetadata("top11_fiat_mobi", "#11 Fiat Mobi — Vermelho", "Hatch Compacto • Vermelho"));
        l.add(fromMetadata("top12_renault_kwid", "#12 Renault Kwid — Laranja", "Hatch Compacto • Laranja Ocre"));
        l.add(fromMetadata("top13_chevrolet_tracker", "#13 Chevrolet Tracker — Azul", "SUV • Azul Eclipse"));
        l.add(fromMetadata("top14_toyota_yaris_cross", "#14 Toyota Yaris Cross — Dourado", "SUV Compacto • Champagne Dourado"));
        l.add(fromMetadata("top15_jeep_compass", "#15 Jeep Compass — Verde", "SUV Médio • Verde Recon"));
        l.add(fromMetadata("top16_vw_nivus", "#16 VW Nivus — Cinza", "SUV Coupé • Cinza Moonstone"));
        l.add(fromMetadata("top17_fiat_fastback", "#17 Fiat Fastback — Vermelho", "SUV Coupé • Vermelho Montecarlo"));
        l.add(fromMetadata("top18_toyota_hilux", "#18 Toyota Hilux — Branco", "Picape Média • Branco Pérola"));
        l.add(fromMetadata("top19_fiat_toro", "#19 Fiat Toro — Azul", "Picape • Azul Jazz"));
        l.add(fromMetadata("top20_toyota_corolla_cross", "#20 Toyota Corolla Cross — Azul", "SUV Médio • Azul Metálico"));
        l.add(fromMetadata("top21_jeep_renegade", "#21 Jeep Renegade — Laranja", "SUV Compacto • Laranja Metálico"));
        l.add(fromMetadata("top22_nissan_kicks", "#22 Nissan Kicks — Cinza", "SUV Compacto • Cinza Grafite"));
        l.add(fromMetadata("top23_fiat_pulse", "#23 Fiat Pulse — Azul", "SUV Compacto • Azul Amalfi"));
        l.add(fromMetadata("top24_chevrolet_onix_plus", "#24 Chevrolet Onix Plus — Branco", "Sedan • Branco Summit"));
        l.add(fromMetadata("top25_chevrolet_s10", "#25 Chevrolet S10 — Preto", "Picape Média • Preto Ouro Negro"));
        l.add(fromMetadata("top27_toyota_corolla", "#27 Toyota Corolla — Preto", "Sedan Médio • Preto Eclipse"));
        l.add(fromMetadata("top28_vw_virtus", "#28 VW Virtus — Prata", "Sedan • Prata Sirius"));
        l.add(fromMetadata("top29_byd_song_plus", "#29 BYD Song Plus — Cinza", "SUV Híbrido • Cinza Time Grey"));
        l.add(fromMetadata("top41_honda_city", "#41 Honda City — Prata", "Sedan Touring • Prata Lunar"));
        l.add(fromMetadata("suv_preto", "SUV Esportivo Preto", "SUV Moderno • Preto Metálico"));
        l.add(fromMetadata("gt_vermelho", "Esportivo GT Vermelho", "Coupé Esportivo • Vermelho Metálico"));
        return l;
    }
}
