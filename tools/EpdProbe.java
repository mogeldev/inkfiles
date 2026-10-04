import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Runs inside the device's own boot classpath (via app_process) to describe the ROM's
 * e-ink classes, which are not part of android.jar and therefore cannot be inspected
 * from the build machine.
 */
public class EpdProbe {

    public static void main(String[] args) {
        String[] names = {
                "ntx.fb.Screen",
                "ntx.fb.FrameBufferEx",
                "ntx.fb.FrameBufferEx$Screen",
                "ntx.fb.FrameBufferEx$ScaleType",
                "ntx.epd.WindowManagerServiceEx",
                "de.telekom.epub.utils.ScreenHelper",
        };
        for (String name : names) {
            describe(name);
        }
        System.out.println("PROBE-DONE");
    }

    private static void describe(String name) {
        System.out.println("=== " + name + " ===");
        Class<?> type;
        try {
            type = Class.forName(name);
        } catch (Throwable t) {
            System.out.println("  not present: " + t);
            return;
        }
        System.out.println("  modifiers: " + Modifier.toString(type.getModifiers())
                + " superclass=" + type.getSuperclass());
        for (Class<?> iface : type.getInterfaces()) {
            System.out.println("  implements " + iface.getName());
        }
        for (Field field : type.getDeclaredFields()) {
            System.out.println("  field " + Modifier.toString(field.getModifiers()) + " "
                    + field.getType().getName() + " " + field.getName());
        }
        for (Constructor<?> ctor : type.getDeclaredConstructors()) {
            StringBuilder sb = new StringBuilder("  ctor(");
            Class<?>[] params = ctor.getParameterTypes();
            for (int i = 0; i < params.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(params[i].getName());
            }
            System.out.println(sb.append(") ").append(Modifier.toString(ctor.getModifiers())));
        }
        for (Method method : type.getDeclaredMethods()) {
            StringBuilder sb = new StringBuilder("  method ");
            sb.append(Modifier.toString(method.getModifiers())).append(' ');
            sb.append(method.getReturnType().getName()).append(' ').append(method.getName()).append('(');
            Class<?>[] params = method.getParameterTypes();
            for (int i = 0; i < params.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(params[i].getName());
            }
            sb.append(')');
            System.out.println(sb);
        }
    }
}
