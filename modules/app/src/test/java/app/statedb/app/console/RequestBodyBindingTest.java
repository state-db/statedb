package app.statedb.app.console;

import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.consoleapi.workspace.TerraformProjectsResource;
import app.statedb.consoleapi.workspace.WorkspacesResource;
import app.statedb.pulumiapi.secrets.SecretsResource;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A request-body record names each component with {@code @JsonProperty}. */
class RequestBodyBindingTest {

  @Test
  void everyRecordRequestBodyNamesItsComponentsExplicitly() {
    List<String> unnamed = new ArrayList<>();
    for (Class<?> resource :
        List.of(TerraformProjectsResource.class, WorkspacesResource.class, SecretsResource.class)) {
      for (Method method : resource.getDeclaredMethods()) {
        if (!writes(method)) {
          continue;
        }
        for (Parameter parameter : method.getParameters()) {
          Class<?> type = parameter.getType();
          if (type.isRecord() && !hasJaxRsBinding(parameter)) {
            unnamed.addAll(unnamedComponents(type));
          }
        }
      }
    }
    assertTrue(unnamed.isEmpty(), "request components without @JsonProperty: " + unnamed);
  }

  private static boolean writes(Method method) {
    return method.isAnnotationPresent(POST.class)
        || method.isAnnotationPresent(PUT.class)
        || method.isAnnotationPresent(PATCH.class);
  }

  private static boolean hasJaxRsBinding(Parameter parameter) {
    for (Annotation annotation : parameter.getAnnotations()) {
      if (annotation.annotationType().getPackageName().equals("jakarta.ws.rs")) {
        return true;
      }
    }
    return false;
  }

  private static List<String> unnamedComponents(Class<?> record) {
    RecordComponent[] components = record.getRecordComponents();
    Class<?>[] types = new Class<?>[components.length];
    for (int i = 0; i < components.length; i++) {
      types[i] = components[i].getType();
    }
    Parameter[] parameters;
    try {
      parameters = record.getDeclaredConstructor(types).getParameters();
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
    List<String> unnamed = new ArrayList<>();
    for (int i = 0; i < components.length; i++) {
      JsonProperty name = parameters[i].getAnnotation(JsonProperty.class);
      if (name == null || name.value().isBlank()) {
        unnamed.add(record.getSimpleName() + "." + components[i].getName());
      }
    }
    return unnamed;
  }
}
