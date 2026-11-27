package ru.mas.agent;

import com.fasterxml.jackson.databind.node.ObjectNode;

@FunctionalInterface
interface ModelClient {
    ObjectNode respond(RunState state) throws Exception;
}
