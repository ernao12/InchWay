package com.inchway.netimport;

import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OSM 标签到路网属性的映射（规划 §5.6、附录 A）。
 * 收录范围参考 osmnx 的 walk 网络：机动车专用道、施工中、规划中等不收；没有人行道的普通道路按沿路行走收录。
 */
public final class OsmTags {

    private OsmTags() {
    }

    private static final Set<String> EXCLUDED_HIGHWAY = Set.of(
            "motorway", "motorway_link", "construction", "proposed", "planned", "abandoned", "razed", "disused",
            "raceway", "bus_guideway", "escape", "platform", "services", "rest_area", "bus_stop", "emergency_bay",
            "corridor", "no");
    /** 只有标了可步行或有人行道时才收的道路。 */
    private static final Set<String> FOOT_IF_TAGGED = Set.of("trunk", "trunk_link", "cycleway");
    private static final Set<String> FOOT_YES = Set.of("yes", "designated", "permissive");
    private static final Set<String> ROADS = Set.of(
            "primary", "primary_link", "secondary", "secondary_link", "tertiary", "tertiary_link", "unclassified",
            "residential", "living_street", "service", "track", "road", "trunk", "trunk_link");
    /** 轮椅过不去的路障（转门、旋转栅门、阶梯式栅栏、自行车拦挡）。 */
    private static final Set<String> BLOCKING_BARRIERS = Set.of(
            "turnstile", "full-height_turnstile", "kissing_gate", "stile", "cycle_barrier", "motorcycle_barrier");

    /** 这条路线行人能不能走。allowPrivate：校园片区里 access=private 的内部道路也收。 */
    public static boolean walkable(OsmData.Way w, boolean allowPrivate) {
        String hw = w.tag("highway");
        if (hw == null || w.nodes().size() < 2 || "yes".equals(w.tag("area")) || EXCLUDED_HIGHWAY.contains(hw)
                || "yes".equals(w.tag("indoor"))) {
            return false;
        }
        String foot = w.tag("foot");
        boolean footYes = foot != null && FOOT_YES.contains(foot);
        if ("no".equals(foot) || "use_sidepath".equals(foot)) {
            return false;
        }
        if (FOOT_IF_TAGGED.contains(hw) && !footYes && !hasSidewalk(w)) {
            return false;
        }
        // 人行道单独画了的道路，行人走单独画的人行道，不走道路中心线（否则路线能在任意路口横穿大马路）
        if (ROADS.contains(hw) && !footYes && sidewalkSeparate(w)) {
            return false;
        }
        String access = w.tag("access");
        if ("no".equals(access) && !footYes) {
            return false;
        }
        boolean isPrivate = "private".equals(foot) || ("private".equals(access) && !footYes)
                || "private".equals(w.tag("service"));
        return !isPrivate || allowPrivate;
    }

    static boolean hasSidewalk(OsmData.Way w) {
        for (String k : new String[] {"sidewalk", "sidewalk:both", "sidewalk:left", "sidewalk:right"}) {
            String v = w.tag(k);
            if (v != null && Set.of("both", "left", "right", "yes").contains(v)) {
                return true;
            }
        }
        return false;
    }

    static boolean sidewalkSeparate(OsmData.Way w) {
        return "separate".equals(w.tag("sidewalk")) || "separate".equals(w.tag("sidewalk:both"))
                || ("separate".equals(w.tag("sidewalk:left")) && "separate".equals(w.tag("sidewalk:right")));
    }

    /** 由路线标签得到的边属性；过街信号灯、提示音还会从段内节点补充。 */
    public record WayAttrs(String type, Double widthM, String surface, boolean tactile, Double slopePct,
                           Boolean signal, Boolean audibleSignal, String escalatorDirection) {
    }

    public static WayAttrs attrs(OsmData.Way w) {
        String hw = w.tag("highway");
        String type;
        String escalator = null;
        if ("steps".equals(hw)) {
            String conveying = w.tag("conveying");
            if (conveying != null && !"no".equals(conveying)) {
                type = "ESCALATOR";
                escalator = conveying;   // yes / forward / backward / reversible
            } else if ("yes".equals(w.tag("ramp:wheelchair")) || "yes".equals(w.tag("ramp"))) {
                type = "RAMP";   // 台阶旁有轮椅坡道
            } else {
                type = "STAIRS";
            }
        } else if ("elevator".equals(hw)) {
            type = "ELEVATOR";
        } else if ("crossing".equals(w.tag("footway")) || "crossing".equals(w.tag("cycleway"))
                || ("crossing".equals(w.tag("path")))
                || (w.tag("crossing") != null && Set.of("footway", "path", "cycleway").contains(hw))) {
            type = "CROSSING";
        } else if ("sidewalk".equals(w.tag("footway")) || (ROADS.contains(hw) && hasSidewalk(w))) {
            type = "SIDEWALK";
        } else if ("yes".equals(w.tag("ramp"))) {
            type = "RAMP";
        } else {
            type = "FOOTWAY";
        }
        boolean vertical = Set.of("STAIRS", "ESCALATOR", "ELEVATOR").contains(type);
        return new WayAttrs(type, width(w.tags()), surface(w.tag("surface")), tactile(w.tag("tactile_paving")),
                vertical ? null : incline(w.tag("incline")),
                "CROSSING".equals(type) ? crossingSignal(w.tags()) : null,
                "CROSSING".equals(type) ? sound(w.tags()) : null,
                escalator);
    }

    private static final Pattern NUMBER = Pattern.compile("^\\s*(-?\\d+(?:[.,]\\d+)?)\\s*([a-z%°]*)\\s*$");

    static Double width(Map<String, String> tags) {
        Double w = meters(tags.get("width"));
        if (w == null) {
            w = meters(tags.get("est_width"));
        }
        return w != null && w >= 0.3 && w <= 30 ? w : null;
    }

    private static Double meters(String v) {
        if (v == null) {
            return null;
        }
        Matcher m = NUMBER.matcher(v.toLowerCase());
        if (!m.matches()) {
            return null;
        }
        double x = Double.parseDouble(m.group(1).replace(',', '.'));
        return switch (m.group(2)) {
            case "", "m" -> x;
            case "cm" -> x / 100;
            default -> null;
        };
    }

    static String surface(String s) {
        if (s == null) {
            return null;
        }
        return switch (s) {
            case "asphalt", "concrete", "concrete:plates", "concrete:lanes", "paved", "metal", "wood", "rubber" -> "PAVED";
            case "paving_stones", "sett", "bricks", "unhewn_cobblestone", "cobblestone" -> "BRICK";
            case "tiles", "ceramic" -> "TILE";
            case "gravel", "fine_gravel", "compacted", "dirt", "ground", "earth", "unpaved", "sand", "pebblestone",
                 "mud", "woodchips" -> "GRAVEL";
            case "grass", "grass_paver" -> "GRASS";
            default -> null;
        };
    }

    static boolean tactile(String v) {
        return v != null && Set.of("yes", "contrasted", "primitive").contains(v);
    }

    /** incline 标签换成坡度（%），沿路线方向上坡为正；只写了 up/down 没有数值时为 null。 */
    static Double incline(String v) {
        if (v == null) {
            return null;
        }
        Matcher m = NUMBER.matcher(v.toLowerCase());
        if (!m.matches()) {
            return null;
        }
        double x = Double.parseDouble(m.group(1).replace(',', '.'));
        Double pct = switch (m.group(2)) {
            case "%" -> x;
            case "°" -> Math.tan(Math.toRadians(x)) * 100;
            default -> null;
        };
        return pct != null && Math.abs(pct) <= 50 ? pct : null;
    }

    /** 过街是否有信号灯：明确有为 true，明确没有为 false，不清楚为 null（路由按没有算）。 */
    static Boolean crossingSignal(Map<String, String> tags) {
        String c = tags.get("crossing");
        String signals = tags.get("crossing:signals");
        if ("traffic_signals".equals(c) || "yes".equals(signals) || "traffic_signals".equals(tags.get("highway"))) {
            return true;
        }
        if ("no".equals(signals) || (c != null && Set.of("uncontrolled", "unmarked", "zebra", "marked", "no").contains(c))) {
            return false;
        }
        return null;
    }

    static Boolean sound(Map<String, String> tags) {
        String s = tags.get("traffic_signals:sound");
        if (s == null) {
            return null;
        }
        return !"no".equals(s);
    }

    /** 路缘高差（厘米）：先看 kerb:height，再按 kerb 的类型估：齐平 0、降低 2、斜坡式 3、抬高 12。 */
    static Double kerbCm(Map<String, String> tags) {
        Double cm = kerbRaw(tags);
        return cm == null ? null : Math.round(cm * 10) / 10.0;
    }

    private static Double kerbRaw(Map<String, String> tags) {
        String h = tags.get("kerb:height");
        if (h != null) {
            Matcher m = NUMBER.matcher(h.toLowerCase());
            if (m.matches()) {
                double x = Double.parseDouble(m.group(1).replace(',', '.'));
                return switch (m.group(2)) {
                    case "cm" -> x;
                    case "m" -> x * 100;
                    case "" -> x < 1 ? x * 100 : x;   // 0.03 按米、3 按厘米
                    default -> null;
                };
            }
        }
        String k = tags.get("kerb");
        if (k == null) {
            return null;
        }
        return switch (k) {
            case "flush", "no" -> 0.0;
            case "lowered" -> 2.0;
            case "rolled" -> 3.0;
            case "raised" -> 12.0;
            default -> null;
        };
    }

    static boolean blockingBarrier(Map<String, String> tags) {
        String b = tags.get("barrier");
        return b != null && BLOCKING_BARRIERS.contains(b);
    }

    /** 这个节点上有路网要用的信息，路线要在这里断开。 */
    static boolean splitNode(Map<String, String> tags) {
        return tags.containsKey("kerb") || tags.containsKey("kerb:height") || tags.containsKey("crossing")
                || blockingBarrier(tags) || "subway_entrance".equals(tags.get("railway"))
                || "elevator".equals(tags.get("highway"));
    }
}
