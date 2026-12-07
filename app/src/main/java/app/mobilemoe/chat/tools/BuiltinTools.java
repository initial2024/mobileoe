package app.mobilemoe.chat.tools;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Tools that need no permissions and no network: calculator, date and time, unit conversion. */
public final class BuiltinTools {
    private BuiltinTools() {}

    public static ToolRegistry defaultRegistry() { return defaultRegistry(Clock.systemDefaultZone()); }

    public static ToolRegistry defaultRegistry(Clock clock) {
        return new ToolRegistry().register(new CalculatorTool()).register(new DateTimeTool(clock)).register(new UnitConvertTool());
    }

    private static Object arg(Map<String, Object> args, String... keys) {
        for (String k : keys) {
            Object v = args.get(k);
            if (v != null) return v;
        }
        return null;
    }

    public static final class CalculatorTool implements Tool {
        @Override public String name() { return "calculator"; }

        @Override public String description() {
            return "Evaluates an arithmetic expression exactly (+ - * / % ^, parentheses, sqrt, sin, cos, tan, log, ln, exp, abs, round, min, max, pi, e).";
        }

        @Override public String parameters() { return "{\"expression\": \"string, for example (12+8)*3\"}"; }

        @Override public String run(Map<String, Object> args) {
            Object e = arg(args, "expression", "expr", "input");
            if (e == null) throw new IllegalArgumentException("missing argument \"expression\"");
            String expr = String.valueOf(e).trim();
            return expr + " = " + Calculator.format(Calculator.eval(expr));
        }
    }

    public static final class DateTimeTool implements Tool {
        private final Clock clock;

        public DateTimeTool(Clock clock) { this.clock = clock; }

        @Override public String name() { return "datetime"; }

        @Override public String description() { return "Returns the current date, time and weekday, optionally in another time zone."; }

        @Override public String parameters() { return "{\"timezone\": \"optional IANA name such as Asia/Tokyo or UTC\"}"; }

        @Override public String run(Map<String, Object> args) {
            ZoneId zone = clock.getZone();
            Object tz = arg(args, "timezone", "tz");
            if (tz != null && !String.valueOf(tz).trim().isEmpty()) {
                try {
                    zone = ZoneId.of(String.valueOf(tz).trim());
                } catch (DateTimeException e) {
                    throw new IllegalArgumentException("unknown time zone \"" + tz + "\"");
                }
            }
            ZonedDateTime now = ZonedDateTime.now(clock.withZone(zone));
            return now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " (" + zone + "), "
                    + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + ", unix " + now.toEpochSecond();
        }
    }

    public static final class UnitConvertTool implements Tool {
        private static final class Unit {
            final String category;
            final double factor;   // to the base unit of the category
            Unit(String category, double factor) { this.category = category; this.factor = factor; }
        }

        private static final Map<String, Unit> UNITS = new HashMap<>();

        private static void add(String category, double factor, String... names) {
            Unit u = new Unit(category, factor);
            for (String n : names) {
                if (UNITS.put(n, u) != null) throw new IllegalStateException("duplicate unit name " + n);
            }
        }

        static {
            add("length", 1, "m", "meter", "meters", "metre", "metres");
            add("length", 1000, "km", "kilometer", "kilometers", "kilometre", "kilometres");
            add("length", 0.01, "cm", "centimeter", "centimeters", "centimetre", "centimetres");
            add("length", 0.001, "mm", "millimeter", "millimeters", "millimetre", "millimetres");
            add("length", 1e-6, "um", "micrometer", "micrometers", "micron", "microns");
            add("length", 1609.344, "mi", "mile", "miles");
            add("length", 0.9144, "yd", "yard", "yards");
            add("length", 0.3048, "ft", "foot", "feet");
            add("length", 0.0254, "in", "inch", "inches");
            add("length", 1852, "nmi", "nauticalmile", "nauticalmiles");
            add("mass", 1, "kg", "kilogram", "kilograms", "kilo", "kilos");
            add("mass", 0.001, "g", "gram", "grams");
            add("mass", 1e-6, "mg", "milligram", "milligrams");
            add("mass", 1000, "t", "tonne", "tonnes", "metricton", "metrictons");
            add("mass", 0.45359237, "lb", "lbs", "pound", "pounds");
            add("mass", 0.028349523125, "oz", "ounce", "ounces");
            add("mass", 6.35029318, "st", "stone", "stones");
            add("volume", 1, "l", "liter", "liters", "litre", "litres");
            add("volume", 0.001, "ml", "milliliter", "milliliters", "millilitre", "millilitres");
            add("volume", 1000, "m3", "cubicmeter", "cubicmeters");
            add("volume", 3.785411784, "gal", "gallon", "gallons");
            add("volume", 0.946352946, "qt", "quart", "quarts");
            add("volume", 0.473176473, "pt", "pint", "pints");
            add("volume", 0.2365882365, "cup", "cups");
            add("volume", 0.0295735295625, "floz", "fluidounce", "fluidounces");
            add("volume", 0.01478676478125, "tbsp", "tablespoon", "tablespoons");
            add("volume", 0.00492892159375, "tsp", "teaspoon", "teaspoons");
            add("speed", 1, "m/s", "mps");
            add("speed", 1 / 3.6, "km/h", "kmh", "kph");
            add("speed", 0.44704, "mph");
            add("speed", 1852 / 3600.0, "kn", "knot", "knots");
            add("speed", 0.3048, "ft/s", "fps");
            add("time", 1, "s", "sec", "second", "seconds");
            add("time", 0.001, "ms", "millisecond", "milliseconds");
            add("time", 60, "min", "minute", "minutes");
            add("time", 3600, "h", "hr", "hour", "hours");
            add("time", 86400, "d", "day", "days");
            add("time", 604800, "wk", "week", "weeks");
            add("data", 1, "byte", "bytes");
            add("data", 0.125, "bit", "bits");
            add("data", 1e3, "kb", "kilobyte", "kilobytes");
            add("data", 1e6, "mb", "megabyte", "megabytes");
            add("data", 1e9, "gb", "gigabyte", "gigabytes");
            add("data", 1e12, "tb", "terabyte", "terabytes");
            add("data", 1024, "kib");
            add("data", 1048576, "mib");
            add("data", 1073741824, "gib");
            add("data", 1099511627776.0, "tib");
            add("area", 1, "m2", "squaremeter", "squaremeters");
            add("area", 1e6, "km2", "squarekilometer", "squarekilometers");
            add("area", 1e-4, "cm2", "squarecentimeter", "squarecentimeters");
            add("area", 1e4, "ha", "hectare", "hectares");
            add("area", 4046.8564224, "acre", "acres");
            add("area", 0.09290304, "ft2", "sqft", "squarefoot", "squarefeet");
            add("area", 6.4516e-4, "in2", "sqin", "squareinch", "squareinches");
            add("area", 2589988.110336, "mi2", "sqmi", "squaremile", "squaremiles");
            add("temperature", 0, "c", "celsius", "degc");
            add("temperature", 0, "f", "fahrenheit", "degf");
            add("temperature", 0, "k", "kelvin");
        }

        @Override public String name() { return "unit_convert"; }

        @Override public String description() {
            return "Converts a value between units of length, mass, volume, speed, time, data size, area or temperature.";
        }

        @Override public String parameters() { return "{\"value\": \"number\", \"from\": \"unit, e.g. km\", \"to\": \"unit, e.g. mi\"}"; }

        @Override public String run(Map<String, Object> args) {
            Object v = arg(args, "value", "amount", "number");
            Object from = arg(args, "from", "from_unit");
            Object to = arg(args, "to", "to_unit");
            if (v == null || from == null || to == null) throw new IllegalArgumentException("arguments \"value\", \"from\" and \"to\" are required");
            double value;
            if (v instanceof Number) value = ((Number) v).doubleValue();
            else {
                try {
                    value = Double.parseDouble(String.valueOf(v).trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("\"value\" must be a number");
                }
            }
            double r = convert(value, String.valueOf(from), String.valueOf(to));
            return Calculator.format(value) + " " + from + " = " + Calculator.format(r) + " " + to;
        }

        static String norm(String u) {
            return u.trim().toLowerCase(Locale.ROOT).replace("\u00b0", "").replace("\u00b2", "2").replace("\u00b3", "3")
                    .replace(" ", "").replace("\u00b5", "u");
        }

        public static double convert(double value, String fromUnit, String toUnit) {
            Unit f = UNITS.get(norm(fromUnit));
            Unit t = UNITS.get(norm(toUnit));
            if (f == null) throw new IllegalArgumentException("unknown unit \"" + fromUnit + "\"");
            if (t == null) throw new IllegalArgumentException("unknown unit \"" + toUnit + "\"");
            if (!f.category.equals(t.category)) throw new IllegalArgumentException("cannot convert " + f.category + " to " + t.category);
            if (f.category.equals("temperature")) {
                double c = toCelsius(value, norm(fromUnit));
                return fromCelsius(c, norm(toUnit));
            }
            return value * f.factor / t.factor;
        }

        private static double toCelsius(double v, String u) {
            if (u.equals("f") || u.equals("fahrenheit") || u.equals("degf")) return (v - 32) * 5.0 / 9.0;
            if (u.equals("k") || u.equals("kelvin")) return v - 273.15;
            return v;
        }

        private static double fromCelsius(double c, String u) {
            if (u.equals("f") || u.equals("fahrenheit") || u.equals("degf")) return c * 9.0 / 5.0 + 32;
            if (u.equals("k") || u.equals("kelvin")) return c + 273.15;
            return c;
        }
    }
}
