package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelTurn;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TokenUsage;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolCall;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolDefinition;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Traduce una vuelta neutral del ciclo al formato documentado de cada proveedor. OpenAI usa Responses en modo sin
 * estado ({@code store=false}) y reenvía sin cambios los elementos de salida, incluido el razonamiento cifrado. Groq
 * usa Chat Completions porque su Responses API no documenta la forma de las llamadas a funciones.
 */
interface ToolCallingCodec {
  JsonNodeFactory JSON = JsonNodeFactory.instance;

  String provider();

  String path();

  ObjectNode request(String model, LanguageModelProperties properties, ModelRequest request);

  ModelTurn parse(JsonNode response);

  ToolCallingCodec RESPONSES = new Responses();
  ToolCallingCodec CHAT_COMPLETIONS = new ChatCompletions();

  static ToolCallingCodec forProvider(String provider) {
    return "openai".equals(provider) ? RESPONSES : CHAT_COMPLETIONS;
  }

  private static String arguments(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) return "{}";
    return node.isTextual() ? node.asText() : node.toString();
  }

  private static void requireProvider(ModelOutput output, String provider) {
    if (!provider.equals(output.provider())) {
      throw new IllegalArgumentException("La salida de " + output.provider() + " no puede reenviarse a " + provider);
    }
  }

  final class Responses implements ToolCallingCodec {
    @Override public String provider() { return "openai"; }

    @Override public String path() { return "/responses"; }

    @Override
    public ObjectNode request(String model, LanguageModelProperties properties, ModelRequest request) {
      ObjectNode body = JSON.objectNode();
      body.put("model", model);
      body.put("instructions", request.instructions());
      ArrayNode input = body.putArray("input");
      for (var item : request.transcript()) {
        switch (item) {
          case UserInput user -> input.addObject().put("role", "user").put("content", user.text());
          case ModelOutput output -> {
            requireProvider(output, provider());
            output.items().forEach(input::add);
          }
          case ToolOutput result -> input.addObject().put("type", "function_call_output")
              .put("call_id", result.callId()).put("output", result.output());
        }
      }
      if (!request.tools().isEmpty()) {
        ArrayNode tools = body.putArray("tools");
        for (ToolDefinition tool : request.tools()) {
          ObjectNode definition = tools.addObject();
          definition.put("type", "function");
          definition.put("name", tool.name());
          definition.put("description", tool.description());
          definition.set("parameters", tool.parameters());
          definition.put("strict", true);
        }
        body.put("tool_choice", request.toolsEnabled() ? "auto" : "none");
        body.put("parallel_tool_calls", false);
      }
      body.put("store", false);
      body.put("max_output_tokens", properties.maxOutputTokens());
      if (!properties.reasoningEffort().isBlank()) body.putObject("reasoning").put("effort", properties.reasoningEffort());
      if (properties.temperature() != null) body.put("temperature", properties.temperature());
      return body;
    }

    @Override
    public ModelTurn parse(JsonNode response) {
      List<ToolCall> calls = new ArrayList<>();
      List<JsonNode> replay = new ArrayList<>();
      StringBuilder text = new StringBuilder();
      for (JsonNode item : response.path("output")) {
        replay.add(item);
        String type = item.path("type").asText("");
        if ("function_call".equals(type)) {
          calls.add(new ToolCall(item.path("call_id").asText(""), item.path("name").asText(""), arguments(item.path("arguments"))));
        } else if ("message".equals(type)) {
          for (JsonNode content : item.path("content")) {
            if (!"output_text".equals(content.path("type").asText())) continue;
            if (!text.isEmpty()) text.append('\n');
            text.append(content.path("text").asText(""));
          }
        }
      }
      if (text.isEmpty()) text.append(response.path("output_text").asText(""));
      JsonNode usage = response.path("usage");
      TokenUsage tokens = new TokenUsage(usage.path("input_tokens").asLong(0),
          usage.path("input_tokens_details").path("cached_tokens").asLong(0),
          usage.path("output_tokens").asLong(0),
          usage.path("output_tokens_details").path("reasoning_tokens").asLong(0));
      boolean incomplete = "incomplete".equals(response.path("status").asText(""));
      return new ModelTurn(text.toString(), calls, new ModelOutput(provider(), replay), tokens, incomplete);
    }
  }

  final class ChatCompletions implements ToolCallingCodec {
    private static final Set<String> EFFORTS = Set.of("low", "medium", "high");

    @Override public String provider() { return "groq"; }

    @Override public String path() { return "/chat/completions"; }

    @Override
    public ObjectNode request(String model, LanguageModelProperties properties, ModelRequest request) {
      ObjectNode body = JSON.objectNode();
      body.put("model", model);
      ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "system").put("content", request.instructions());
      for (var item : request.transcript()) {
        switch (item) {
          case UserInput user -> messages.addObject().put("role", "user").put("content", user.text());
          case ModelOutput output -> {
            requireProvider(output, provider());
            output.items().forEach(messages::add);
          }
          case ToolOutput result -> messages.addObject().put("role", "tool").put("tool_call_id", result.callId())
              .put("name", result.name()).put("content", result.output());
        }
      }
      if (!request.tools().isEmpty()) {
        ArrayNode tools = body.putArray("tools");
        for (ToolDefinition tool : request.tools()) {
          ObjectNode function = tools.addObject().put("type", "function").putObject("function");
          function.put("name", tool.name());
          function.put("description", tool.description());
          function.set("parameters", tool.parameters());
        }
        body.put("tool_choice", request.toolsEnabled() ? "auto" : "none");
        body.put("parallel_tool_calls", false);
      }
      body.put("max_completion_tokens", properties.maxOutputTokens());
      if (EFFORTS.contains(properties.reasoningEffort())) body.put("reasoning_effort", properties.reasoningEffort());
      if (properties.temperature() != null) body.put("temperature", properties.temperature());
      return body;
    }

    @Override
    public ModelTurn parse(JsonNode response) {
      JsonNode choice = response.path("choices").path(0);
      JsonNode message = choice.path("message");
      String text = message.path("content").isTextual() ? message.path("content").asText() : "";
      List<ToolCall> calls = new ArrayList<>();
      ObjectNode assistant = JSON.objectNode().put("role", "assistant");
      if (!text.isBlank()) assistant.put("content", text);
      if (message.path("tool_calls").isArray() && !message.path("tool_calls").isEmpty()) {
        ArrayNode replayCalls = assistant.putArray("tool_calls");
        for (JsonNode call : message.path("tool_calls")) {
          String id = call.path("id").asText("");
          String name = call.path("function").path("name").asText("");
          String arguments = arguments(call.path("function").path("arguments"));
          calls.add(new ToolCall(id, name, arguments));
          replayCalls.addObject().put("id", id).put("type", "function")
              .putObject("function").put("name", name).put("arguments", arguments);
        }
      }
      JsonNode usage = response.path("usage");
      TokenUsage tokens = new TokenUsage(usage.path("prompt_tokens").asLong(0),
          usage.path("prompt_tokens_details").path("cached_tokens").asLong(0),
          usage.path("completion_tokens").asLong(0),
          usage.path("completion_tokens_details").path("reasoning_tokens").asLong(0));
      boolean incomplete = "length".equals(choice.path("finish_reason").asText(""));
      return new ModelTurn(text, calls, new ModelOutput(provider(), List.of(assistant)), tokens, incomplete);
    }
  }
}
