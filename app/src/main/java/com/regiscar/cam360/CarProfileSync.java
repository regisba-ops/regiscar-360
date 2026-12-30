package com.regiscar.cam360;

import android.graphics.Color;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Syncs the active car model AND the full Garage catalog from RegisCar Launcher
 * (/sdcard/RegisCar/selected_car.json, /sdcard/RegisCar/garage_catalog.json, /sdcard/RegisCar/cars/)
 * and maps EVERY car model (built-in + custom user cars) to its 3D body silhouette
 * (Hatch, SUV, SUV Coupé, Sedan, Pickup, Coupé GT) and metallic paint color.
 */
public class CarProfileSync {
    public static final int BODY_HATCH = 0;
    public static final int BODY_SUV = 1;
    public static final int BODY_SEDAN = 2;
    public static final int BODY_PICKUP = 3;
    public static final int BODY_COUPE = 4;
    public static final int BODY_SUV_COUPE = 5;

    public static class Car3DProfile {
        public final String id;
        public final String name;
        public final String subtitle;
        public final int bodyType;
        public final int paintColor;
        public final String paintColorId;
        public final boolean isCustomGarage;

        public Car3DProfile(String id, String name, String subtitle, int bodyType, int paintColor, String paintColorId) {
            this(id, name, subtitle, bodyType, paintColor, paintColorId, false);
        }

        public Car3DProfile(String id, String name, String subtitle, int bodyType, int paintColor, String paintColorId, boolean isCustomGarage) {
            this.id = id;
            this.name = name;
            this.subtitle = subtitle;
            this.bodyType = bodyType;
            this.paintColor = paintColor;
            this.paintColorId = (paintColorId == null || paintColorId.isEmpty())
                    ? RealisticCarRecolorer.COLOR_ORIGINAL : paintColorId;
            this.isCustomGarage = isCustomGarage;
        }

        public Car3DProfile withPaintColorId(String newColorId) {
            String cid = (newColorId == null || newColorId.isEmpty())
                    ? RealisticCarRecolorer.COLOR_ORIGINAL : newColorId;
            int rgb = RealisticCarRecolorer.COLOR_ORIGINAL.equalsIgnoreCase(cid)
                    ? inferPaintColor(((id != null ? id : "") + " " + (name != null ? name : "") + " " + (subtitle != null ? subtitle : "")).toLowerCase(Locale.US))
                    : RealisticCarRecolorer.getColorById(cid).swatchColor;
            return new Car3DProfile(id, name, subtitle, bodyType, rgb, cid, isCustomGarage);
        }

        public String getBodyLabel() {
            switch (bodyType) {
                case BODY_SUV: return "SUV";
                case BODY_SUV_COUPE: return "SUV Coupé";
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

    public static File getCatalogSyncFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "garage_catalog.json");
    }

    public static File getCustom360DirForCar(String carId) {
        if (carId == null || carId.trim().isEmpty()) return null;
        String safe = carId.trim().toLowerCase(Locale.US).replaceAll("[^a-z0-9_-]", "_");
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar/360_cars/" + safe);
        return (dir.exists() && dir.isDirectory()) ? dir : null;
    }

    public static boolean hasCustom360Pack(String carId) {
        File dir = getCustom360DirForCar(carId);
        if (dir == null) return false;
        boolean hasTop = new File(dir, "top.png").exists() || new File(dir, "top.webp").exists();
        boolean hasRear = new File(dir, "rear.png").exists() || new File(dir, "rear.webp").exists();
        return hasTop && hasRear;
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
                boolean custom = id.startsWith("custom:");
                return fromMetadata(id, name, sub, paintColorId, custom);
            }
        } catch (Exception ignored) {}
        return getAllBuiltInProfiles().get(0);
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
        return fromMetadata(id, name, subtitle, "", false);
    }

    public static Car3DProfile fromMetadata(String id, String name, String subtitle, String explicitColorId) {
        return fromMetadata(id, name, subtitle, explicitColorId, id != null && id.startsWith("custom:"));
    }

    public static Car3DProfile fromMetadata(String id, String name, String subtitle, String explicitColorId, boolean isCustom) {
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
        return new Car3DProfile(id, name, subtitle, body, color, resolvedColorId, isCustom);
    }

    private static String inferPaintColorId(String s) {
        if (s == null) return RealisticCarRecolorer.COLOR_ORIGINAL;
        if (s.contains("grafite") || s.contains("cinza") || s.contains("grey") || s.contains("gray") || s.contains("steel")) return "grafite";
        if (s.contains("vermelho") || s.contains("red")) return "vermelho";
        if (s.contains("vinho") || s.contains("bordo") || s.contains("bordô")) return "vinho";
        if (s.contains("azul marinho") || s.contains("marinho")) return "azul_marinho";
        if (s.contains("azul") || s.contains("blue")) return "azul";
        if (s.contains("branco") || s.contains("white")) return "branco";
        if (s.contains("preto") || s.contains("black") || s.contains("carbon") || s.contains("cosmos")) return "preto";
        if (s.contains("verde") || s.contains("green")) return "verde";
        if (s.contains("laranja") || s.contains("orange")) return "laranja";
        if (s.contains("amarelo") || s.contains("yellow")) return "amarelo";
        if (s.contains("dourado") || s.contains("champagne") || s.contains("bege")) return "bege";
        return RealisticCarRecolorer.COLOR_ORIGINAL;
    }

    /**
     * Resolves the realistic 7-angle studio sprite set for ANY Garage car:
     * 1) Custom per-car drop-in pack at /sdcard/RegisCar/360_cars/<safeId>/ (returns "custom:<path>")
     * 2) Exact model packs (fit2007, tucson2018)
     * 3) Photorealistic SUV/Hatch body packs automatically recolored to the car's exact factory paint + real plate!
     * Returns "" for Sedan/Pickup/GT when no custom pack is installed (uses crisp 3D + real plate).
     */
    public static String resolveRealisticSetId(Car3DProfile p) {
        if (p == null) return "fit2007";
        if (hasCustom360Pack(p.id)) {
            File dir = getCustom360DirForCar(p.id);
            if (dir != null) return "custom:" + dir.getAbsolutePath();
        }
        String id = p.id != null ? p.id.toLowerCase(Locale.US) : "";
        String nm = p.name != null ? p.name.toLowerCase(Locale.US) : "";
        if (id.contains("tucson") || nm.contains("tucson")) return "tucson2018";
        if (id.contains("honda_fit") || nm.contains("honda fit 2007") || nm.contains("fit 2007")) return "fit2007";
        if (p.bodyType == BODY_SUV || p.bodyType == BODY_SUV_COUPE) return "tucson2018";
        if (p.bodyType == BODY_HATCH) return "fit2007";
        return "";
    }

    public static boolean hasRealisticPack(Car3DProfile p) {
        String s = resolveRealisticSetId(p);
        return s != null && !s.isEmpty();
    }

    private static int inferBodyType(String s) {
        if (s.contains("picape") || s.contains("strada") || s.contains("saveiro") || s.contains("hilux")
                || s.contains("toro") || s.contains("s10") || s.contains("ranger") || s.contains("rampage")
                || s.contains("montana") || s.contains("triton") || s.contains("l200") || s.contains("amarok")
                || s.contains("frontier") || s.contains("maverick")) {
            return BODY_PICKUP;
        }
        if ((s.contains("suv") && (s.contains("coup") || s.contains("fastback")))
                || s.contains("hrv_2027") || s.contains("hr-v 2027")
                || s.contains("nivus") || s.contains("fastback") || s.contains("basalt") || s.contains("haval")) {
            return BODY_SUV_COUPE;
        }
        if (s.contains("gt") || (s.contains("esportivo") && s.contains("coup") && !s.contains("suv"))
                || s.contains("mustang") || s.contains("camaro") || s.contains("porsche") || s.contains("ferrari")) {
            return BODY_COUPE;
        }
        if (s.contains("suv") || s.contains("hr-v") || s.contains("hrv") || s.contains("cr-v") || s.contains("crv")
                || s.contains("tera") || s.contains("t-cross") || s.contains("tcross") || s.contains("creta")
                || s.contains("tracker") || s.contains("yaris cross") || s.contains("compass")
                || s.contains("corolla cross") || s.contains("renegade") || s.contains("kicks")
                || s.contains("pulse") || s.contains("song plus") || s.contains("sportage")
                || s.contains("tiggo") || s.contains("kardian") || s.contains("2008")
                || s.contains("commander") || s.contains("duster") || s.contains("spin")
                || s.contains("taos") || s.contains("tucson") || s.contains("ecosport")
                || s.contains("rav4") || s.contains("sw4") || s.contains("pajero") || s.contains("trailblazer")) {
            return BODY_SUV;
        }
        if (s.contains("sedan") || s.contains("civic") || s.contains("onix plus")
                || (s.contains("corolla") && !s.contains("cross"))
                || s.contains("virtus") || (s.contains("city") && !s.contains("hatch"))
                || s.contains("cronos") || s.contains("versa") || s.contains("byd king")
                || s.contains("king") || s.contains("sentra") || s.contains("jetta") || s.contains("hb20s")) {
            return BODY_SEDAN;
        }
        return BODY_HATCH;
    }

    private static int inferPaintColor(String s) {
        if (s.contains("laranja") || s.contains("orange")) return Color.parseColor("#E35B18");
        if (s.contains("vermelho") || s.contains("red") || s.contains("vinho") || s.contains("bordo")) return Color.parseColor("#C91E28");
        if (s.contains("amalfi") || s.contains("azul claro") || s.contains("spring")) return Color.parseColor("#4D94CC");
        if (s.contains("azul") || s.contains("blue")) return Color.parseColor("#1D5BB8");
        if (s.contains("verde") || s.contains("green")) return Color.parseColor("#2B8C59");
        if (s.contains("dourado") || s.contains("champagne") || s.contains("amarelo")) return Color.parseColor("#CBA765");
        if (s.contains("branco") || s.contains("white")) return Color.parseColor("#E8EDF2");
        if (s.contains("preto") || s.contains("black")) return Color.parseColor("#242A34");
        if (s.contains("cinza") || s.contains("grafite") || s.contains("grey") || s.contains("gray") || s.contains("steel")) return Color.parseColor("#677180");
        return Color.parseColor("#BCC6D4"); // Prata metálico default
    }

    /**
     * Returns the FULL unified Garage 360 catalog:
     * 1. All synced Garage models from RegisCar Launcher (/sdcard/RegisCar/garage_catalog.json) with user's chosen paint colors
     * 2. All 57 built-in models (Honda family + Top 50 Brasil 2026 + Kia Sportage + Classics)
     * 3. Any custom user cars saved in /sdcard/RegisCar/cars/ (created/downloaded in Launcher's Garage!)
     */
    public static List<Car3DProfile> getAllAvailableProfiles() {
        Map<String, Car3DProfile> merged = new LinkedHashMap<String, Car3DProfile>();

        // 1. Built-in 57 profiles (exact match with Launcher Garage + full Top 50 Brasil + Sportage)
        for (Car3DProfile p : getAllBuiltInProfiles()) {
            merged.put(p.id, p);
        }

        // 2. Synced Garage catalog exported by RegisCar Launcher (updates paintColor & adds any newly added cars!)
        try {
            File catFile = getCatalogSyncFile();
            if (catFile.exists() && catFile.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(catFile), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONArray arr = new JSONArray(sb.toString());
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    String name = o.optString("name", "").trim();
                    String sub = o.optString("subtitle", "").trim();
                    String paint = o.optString("paintColor", "").trim();
                    if (id.isEmpty() || name.isEmpty()) continue;
                    boolean custom = id.startsWith("custom:");
                    Car3DProfile synced = fromMetadata(id, name, sub, paint, custom);
                    merged.put(id, synced);
                }
            }
        } catch (Exception ignored) {}

        // 3. Direct scan of /sdcard/RegisCar/cars/ so even offline user-added cars appear immediately in 360°!
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar/cars");
            if (dir.exists() && dir.isDirectory()) {
                File[] files = dir.listFiles();
                if (files != null) {
                    Arrays.sort(files, new Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return a.getName().compareToIgnoreCase(b.getName());
                        }
                    });
                    for (File f : files) {
                        if (!f.isFile() || f.length() < 1024) continue;
                        String low = f.getName().toLowerCase(Locale.US);
                        if (low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".webp")) {
                            String id = "custom:" + f.getAbsolutePath();
                            if (!merged.containsKey(id)) {
                                String base = f.getName().replaceAll("\\.[^.]+$", "").replace('_', ' ');
                                merged.put(id, fromMetadata(id, base, "Carro da Garagem Personalizada", "", true));
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        return new ArrayList<Car3DProfile>(merged.values());
    }

    public static List<Car3DProfile> getAllBuiltInProfiles() {
        List<Car3DProfile> l = new ArrayList<Car3DProfile>();
        // Família Honda & Especiais
        l.add(fromMetadata("honda_fit_2007_prata", "Honda Fit 2007 Prata", "Hatchback • 1ª Geração (GD) • Prata Metálico", "original"));
        l.add(fromMetadata("honda_fit_2007_grafite", "Honda Fit 2007 Grafite", "Hatchback • 1ª Geração (GD) • Cinza Grafite Metálico", "grafite"));
        l.add(fromMetadata("honda_hrv_2021_prata", "Honda HR-V 2021 Prata", "SUV Compacto • Geração RU • Prata Metálico"));
        l.add(fromMetadata("honda_hrv_2027_prata", "Honda HR-V 2027 Prata", "SUV Coupé • Nova Geração • Prata Metálico"));
        l.add(fromMetadata("honda_crv_2015_prata", "Honda CR-V 2015 Prata", "SUV Médio • 4ª Geração (RM) • Prata Metálico"));
        l.add(fromMetadata("honda_civic_prata", "Honda Civic G10 Prata", "Sedan Esportivo • Prata Metálico"));
        l.add(fromMetadata("kia_sportage_2015_cinza", "Kia Sportage 2015 Cinza", "SUV Médio • 3ª Geração • Cinza Metálico"));
        l.add(fromMetadata("hyundai_new_tucson_2018_prata", "Hyundai New Tucson 2018 Prata", "SUV Médio • Geração TL • Prata Metálico", "original"));
        l.add(fromMetadata("vw_polo_comfortline_2018_preto", "VW Polo Comfortline 2018 Preto", "Hatchback • 200 TSI Comfortline • Preto Ninja", "preto"));

        // Top 50 Brasil 2026 (todos os modelos da Garagem + catálogo expandido)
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
        l.add(fromMetadata("top11_fiat_mobi", "#11 Fiat Mobi — Vermelho", "Hatch Compacto • Vermelho Montecarlo"));
        l.add(fromMetadata("top12_renault_kwid", "#12 Renault Kwid — Laranja", "Hatch Compacto • Laranja Ocre"));
        l.add(fromMetadata("top13_chevrolet_tracker", "#13 Chevrolet Tracker — Azul", "SUV • Azul Eclipse"));
        l.add(fromMetadata("top14_toyota_yaris_cross", "#14 Toyota Yaris Cross — Dourado", "SUV Compacto • Champagne Metálico"));
        l.add(fromMetadata("top15_jeep_compass", "#15 Jeep Compass — Verde", "SUV Médio • Verde Recon"));
        l.add(fromMetadata("top16_vw_nivus", "#16 VW Nivus — Cinza", "SUV Coupé • Cinza Moonstone"));
        l.add(fromMetadata("top17_fiat_fastback", "#17 Fiat Fastback — Vermelho", "SUV Coupé • Vermelho Montecarlo"));
        l.add(fromMetadata("top18_toyota_hilux", "#18 Toyota Hilux — Branco", "Picape Média • Branco Pérola"));
        l.add(fromMetadata("top19_fiat_toro", "#19 Fiat Toro — Azul", "Picape • Azul Jazz"));
        l.add(fromMetadata("top20_toyota_corolla_cross", "#20 Toyota Corolla Cross — Azul", "SUV Médio • Azul Metálico"));
        l.add(fromMetadata("top21_jeep_renegade", "#21 Jeep Renegade — Laranja", "SUV Compacto • Laranja Metálico"));
        l.add(fromMetadata("top22_nissan_kicks", "#22 Nissan Kicks — Cinza", "SUV Compacto • Cinza Grafite"));
        l.add(fromMetadata("top23_fiat_pulse", "#23 Fiat Pulse — Azul", "SUV Compacto • Azul Amalfi"));
        l.add(fromMetadata("top24_chevrolet_onix_plus", "#24 Chevrolet Onix Plus — Branco", "Sedan Compacto • Branco Summit"));
        l.add(fromMetadata("top25_fiat_cronos", "#25 Fiat Cronos — Branco", "Sedan • Branco Banchisa"));
        l.add(fromMetadata("top27_toyota_corolla", "#27 Toyota Corolla — Preto", "Sedan Médio • Preto Eclipse"));
        l.add(fromMetadata("top28_vw_virtus", "#28 VW Virtus — Prata", "Sedan • Prata Sirius"));
        l.add(fromMetadata("top29_byd_song_plus", "#29 BYD Song Plus — Cinza", "SUV Híbrido • Cinza Time Grey"));
        l.add(fromMetadata("top30_gwm_haval_h6", "#30 GWM Haval H6 — Cinza", "SUV Coupé Híbrido • Cinza Steel"));
        l.add(fromMetadata("top31_caoa_chery_tiggo7", "#31 CAOA Chery Tiggo 7 — Branco", "SUV Médio • Branco Perolizado"));
        l.add(fromMetadata("top32_renault_kardian", "#32 Renault Kardian — Laranja", "SUV Compacto • Laranja Energie"));
        l.add(fromMetadata("top33_ford_ranger", "#33 Ford Ranger — Prata", "Picape Média • Prata Geada"));
        l.add(fromMetadata("top25_chevrolet_s10", "#34 Chevrolet S10 — Preto", "Picape Média • Preto Ouro Negro"));
        l.add(fromMetadata("top35_ram_rampage", "#35 Ram Rampage — Vermelho", "Picape • Vermelho Flame"));
        l.add(fromMetadata("top36_chevrolet_montana", "#36 Chevrolet Montana — Verde", "Picape • Verde Safari"));
        l.add(fromMetadata("top37_citroen_basalt", "#37 Citroën Basalt — Branco", "SUV Coupé • Branco Banquise"));
        l.add(fromMetadata("top38_byd_dolphin", "#38 BYD Dolphin — Cinza", "Hatch Elétrico • Cinza Dolomite"));
        l.add(fromMetadata("top39_peugeot_2008", "#39 Peugeot 2008 — Azul", "SUV Compacto • Azul Vertigo"));
        l.add(fromMetadata("top40_chevrolet_spin", "#40 Chevrolet Spin — Prata", "SUV / Crossover • Prata Switchblade"));
        l.add(fromMetadata("top41_honda_city", "#41 Honda City — Prata", "Sedan Touring • Prata Lunar"));
        l.add(fromMetadata("top42_honda_city_hatch", "#42 Honda City Hatch — Azul", "Hatchback • Azul Cósmico"));
        l.add(fromMetadata("top43_jeep_commander", "#43 Jeep Commander — Preto", "SUV Grande 7 Lugares • Preto Carbon"));
        l.add(fromMetadata("top44_renault_duster", "#44 Renault Duster — Cinza", "SUV • Cinza Cassiopée"));
        l.add(fromMetadata("top45_peugeot_208", "#45 Peugeot 208 — Branco", "Hatch • Branco Nacré"));
        l.add(fromMetadata("top46_citroen_c3", "#46 Citroën C3 — Azul", "Hatch • Azul Spring / Teto Branco"));
        l.add(fromMetadata("top47_caoa_chery_tiggo5x", "#47 CAOA Chery Tiggo 5X — Prata", "SUV Compacto • Prata Metálico"));
        l.add(fromMetadata("top48_byd_king", "#48 BYD King — Preto", "Sedan Híbrido • Preto Cosmos"));
        l.add(fromMetadata("top49_nissan_versa", "#49 Nissan Versa — Prata", "Sedan • Prata Classic"));
        l.add(fromMetadata("top50_mitsubishi_triton", "#50 Mitsubishi Triton — Branco", "Picape Média • Branco Fuji"));

        // Especiais
        l.add(fromMetadata("suv_preto", "SUV Esportivo Preto", "SUV Moderno • Preto Metálico"));
        l.add(fromMetadata("gt_vermelho", "Esportivo GT Vermelho", "Coupé Esportivo • Vermelho Metálico"));
        return l;
    }
}
