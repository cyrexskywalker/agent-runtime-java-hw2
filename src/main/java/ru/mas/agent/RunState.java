package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public fields are the explicit, versioned on-disk JSON format. No API keys are stored. */
public final class RunState {
    public int version = 2;

    public String runId;
    public String sessionId;
    public String userRequest;
    public ArrayNode extraTools = Json.array();
    public Map<String, String> skillFiles = new LinkedHashMap<>();
    public ObjectNode mcpConfig = Json.obj();
    public ObjectNode marketConfig = Json.obj();
    public String workspace;
    public String policyPath;
    public String mode;
    public String phase;
    public String modelKind;

    public String status = "RUNNING";
    public String pendingId;
    public String finalAnswer;
    public String lastError;

    public ArrayNode messages = Json.array();
    public List<Call> queue = new ArrayList<>();
    public int cursor;
    public Map<String, Action> actions = new LinkedHashMap<>();
    public List<String> planningCallIds = new ArrayList<>();
    public List<ObjectNode> decisions = new ArrayList<>();
    public JsonNode plan;
    public List<ModelAttempt> modelAttempts = new ArrayList<>();
    public Budget limits = new Budget();
    public Budget spent = Budget.empty();
    public Map<String, Task> tasks = new LinkedHashMap<>();
    public String currentTaskId;
    public ChangeJournal.Data journal = new ChangeJournal.Data();

    public static final class ModelAttempt {
        public long number;
        public Long inputTokens;
        public Long outputTokens;
        public String status;
        public String startedAt;
        public String finishedAt;
    }

    public static final class Task {
        public String id;
        public String description;
        public String status = "PENDING";
        public boolean implicit;
        public List<String> dependencies = new ArrayList<>();
        public List<String> tools = new ArrayList<>();
        public List<String> callIds = new ArrayList<>();
        public List<JsonNode> verification = new ArrayList<>();
        public List<ObjectNode> evidence = new ArrayList<>();
    }

    public static final class Call {
        public String id;
        public String name;
        public String rawArguments;
        public boolean eventLogged;
        public String taskId;
        public boolean outputReserved;
        public int outputAllowance;
        public JsonNode arguments;

        public Call() {}

        Call(String id, String name, JsonNode args) {
            this.id = id;
            this.name = name;
            this.arguments = args;
            this.rawArguments = args.toString();
        }
    }

    public static final class Action {
        public Call call;
        public String status = "PENDING";
        public boolean approved;
        public ObjectNode result;
        public List<Attempt> attempts = new ArrayList<>();
    }

    public static final class Attempt {
        public int number;
        public String status;
        public String startedAt;
        public String finishedAt;
        public int reservedResultBytes;
        public ChangeJournal.Tree beforeTree;
        public ChangeJournal.Tree afterTree;
        public String changeDecision;
        public ObjectNode result;
    }
}
