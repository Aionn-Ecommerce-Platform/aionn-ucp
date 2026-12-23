package com.aionn.ucp.adapter.rest.contract;

import com.aionn.ucp.infrastructure.schema.PinnedUcpSchemaValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;

/** JSON serialization + pinned schema validator shared by the UCP REST contract tests. */
abstract class AbstractUcpRestContractTest {

    protected final ObjectMapper objectMapper = new ObjectMapper();
    protected final PinnedUcpSchemaValidator schemaValidator = new PinnedUcpSchemaValidator();

    protected JsonNode json(MvcResult result) throws IOException {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
