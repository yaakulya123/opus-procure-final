package com.example.demo.service;

import com.example.demo.dto.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OpusService {

    private static final Logger log = LoggerFactory.getLogger(OpusService.class);
    private static final String INITIATE_PATH = "/job/initiate";
    private static final String EXECUTE_PATH = "/job/execute";
    private static final String RESULTS_PATH_TEMPLATE = "/job/%s/results";

    private final RestTemplate restTemplate;

    @Value("${opus.base-url}")
    private String baseUrl;

    @Value("${secret_key_opus}")
    private String serviceKey;

    @Value("${process_email_id}")
    private String processEmailId;

    @Value("${process_search_id}")
    private String processSearchId;

    public OpusService(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    /**
     * Form-request flow: initiate search workflow, execute with form payload, then fetch job results.
     * Payload keys: sector, equipment_type, priority_countries, budget_requirements, compliance.
     * Results are fetched from GET /job/{jobExecutionId}/results and returned as SearchResponse.
     */
    public SearchResponse submitFormRequest(FormRequest form) {
        log.info("submitFormRequest called with sector={}, equipment={}", form.getSector(), form.getEquipmentType());
        String jobId = initiateJob(processSearchId, "Form Request", "Processing procurement form request");
        if (jobId == null) {
            throw new RuntimeException("Failed to initiate Opus job");
        }
        log.info("Job initiated, jobId={}", jobId);
        executeJob(jobId, buildFormRequestPayload(form));
        log.info("Job executed, now polling for results...");
        return fetchJobResults(jobId);
    }

    /**
     * Write-email flow: initiate email workflow, then execute with email payload.
     * Payload keys: recipient_email_address_list, workflow_input_bilrvm4oa, workflow_input_smbbm3hf4.
     */
    public Object submitWriteEmail(EmailRequest email) {
        String jobId = initiateJob(processEmailId, "Write Email", "Sending email via workflow");
        if (jobId == null) {
            throw new RuntimeException("Failed to initiate Opus job");
        }
        return executeJob(jobId, buildWriteEmailPayload(email));
    }

    private String initiateJob(String workflowId, String title, String description) {
        String url = baseUrl + INITIATE_PATH;
        log.info("Calling Opus initiate: URL={}, workflowId={}", url, workflowId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("x-service-key", serviceKey);

        JobInitiateRequest body = JobInitiateRequest.builder()
                .workflowId(workflowId)
                .title(title)
                .description(description)
                .build();

        try {
            ResponseEntity<JobInitiateResponse> response = restTemplate.exchange(
                    url,
                    HttpMethod.POST,
                    new HttpEntity<>(body, headers),
                    JobInitiateResponse.class
            );
            log.info("Initiate response status={}, body={}", response.getStatusCode(), response.getBody());

            if (response.getBody() == null) {
                return null;
            }
            return response.getBody().getJobIdForExecute();
        } catch (Exception e) {
            log.error("Initiate job FAILED: {}", e.getMessage(), e);
            throw e;
        }
    }

    /**
     * Form-request workflow. jobPayloadSchemaInstance must match exactly:
     * sector, equipment_type, priority_countries, budget_requirements, compliance
     * — type "str", displayName as below; value from FormRequest.
     */
    private Map<String, JobPayloadVariable> buildFormRequestPayload(FormRequest form) {
        Map<String, JobPayloadVariable> payload = new LinkedHashMap<>();
        payload.put("sector", variable(form.getSector(), "str", "sector"));
        payload.put("equipment_type", variable(form.getEquipmentType(), "str", "equipment type"));
        payload.put("priority_countries", variable(form.getPriorityCountries(), "str", "priority countries"));
        payload.put("budget_requirements", variable(form.getBudgetRequirements(), "str", "budget requirements"));
        payload.put("compliance", variable(form.getCompliance(), "str", "compliance"));
        return payload;
    }

    private static JobPayloadVariable variable(String value, String type, String displayName) {
        return JobPayloadVariable.builder()
                .value(value != null ? value : "")
                .type(type)
                .displayName(displayName)
                .build();
    }

    /**
     * Write-email workflow. jobPayloadSchemaInstance must match exactly:
     * recipient_email_address_list, workflow_input_bilrvm4oa, workflow_input_smbbm3hf4
     * — type "str", displayName as below; value from EmailRequest.
     */
    private Map<String, JobPayloadVariable> buildWriteEmailPayload(EmailRequest email) {
        Map<String, JobPayloadVariable> payload = new LinkedHashMap<>();
        payload.put("recipient_email_address_list", variable(email.getRecipientEmailAddressList(), "str", "Recipient Email Address"));
        payload.put("workflow_input_bilrvm4oa", variable(email.getInstructions(), "str", "Instructions"));
        payload.put("workflow_input_smbbm3hf4", variable(email.getPastTemplateStructure(), "str", "Past template structure"));
        return payload;
    }

    private Object executeJob(String jobExecutionId, Map<String, JobPayloadVariable> jobPayloadSchemaInstance) {
        String url = baseUrl + EXECUTE_PATH;
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("x-service-key", serviceKey);

        JobExecuteRequest body = JobExecuteRequest.builder()
                .jobExecutionId(jobExecutionId)
                .jobPayloadSchemaInstance(jobPayloadSchemaInstance)
                .build();

        ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                url,
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                new ParameterizedTypeReference<Map<String, Object>>() {}
        );

        Map<String, Object> responseBody = response.getBody();
        if (responseBody == null || responseBody.isEmpty()) {
            return Map.of("jobExecutionId", jobExecutionId, "status", "executed");
        }
        return responseBody;
    }

    /**
     * GET https://operator.opus.com/job/{jobExecutionId}/results
     *
     * Actual Opus response shape:
     * { "jobResultsPayloadSchema": { "vendors_array": { "value": ["{", "company_product_name\":\"...\",", ...] } } }
     * The value array contains string fragments that form JSON objects separated by "{" and "}".
     */
    private SearchResponse fetchJobResults(String jobExecutionId) {
        String url = baseUrl + String.format(RESULTS_PATH_TEMPLATE, jobExecutionId);
        HttpHeaders headers = new HttpHeaders();
        headers.set("x-service-key", serviceKey);

        log.info("Polling for results: URL={}", url);
        ObjectMapper mapper = new ObjectMapper();

        int maxAttempts = 20;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }

            try {
                ResponseEntity<String> rawResponse = restTemplate.exchange(
                        url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

                if (rawResponse.getStatusCode().value() == 202) {
                    log.info("Poll {}/{}: 202 - still processing", attempt + 1, maxAttempts);
                    continue;
                }

                String body = rawResponse.getBody();
                if (body == null) continue;

                JsonNode root = mapper.readTree(body);
                JsonNode schema = root.path("jobResultsPayloadSchema");
                JsonNode vendorsArray = schema.path("vendors_array").path("value");

                if (!vendorsArray.isArray() || vendorsArray.isEmpty()) {
                    log.info("Poll {}/{}: 200 but no vendors_array value yet", attempt + 1, maxAttempts);
                    continue;
                }

                // Parse the fragmented JSON: join fragments into vendor JSON objects
                List<SearchResponse.VendorEntry> vendors = parseVendorFragments(vendorsArray, mapper);
                log.info("Got {} vendors from Opus!", vendors.size());

                return new SearchResponse(vendors, "AI-powered vendor search completed successfully.");

            } catch (Exception e) {
                log.warn("Poll {}/{} error: {}", attempt + 1, maxAttempts, e.getMessage());
            }
        }

        log.warn("Max attempts reached, returning empty results");
        return new SearchResponse(Collections.emptyList(), null);
    }

    /**
     * The Opus API returns vendor data as an array of string fragments like:
     * ["{", "company_product_name\":\"B&C Steel\",", "match_name\":\"B&C Steel\",", ..., "}",
     *  "{", "company_product_name\":\"Future Buildings\",", ..., "}"]
     * This method reassembles them into proper JSON objects.
     */
    private List<SearchResponse.VendorEntry> parseVendorFragments(JsonNode valueArray, ObjectMapper mapper) {
        List<SearchResponse.VendorEntry> vendors = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inObject = false;

        for (JsonNode fragment : valueArray) {
            String s = fragment.asText().trim();
            if (s.equals("{")) {
                current = new StringBuilder("{");
                inObject = true;
            } else if (s.equals("}")) {
                current.append("}");
                inObject = false;
                // Try to parse the assembled JSON object
                try {
                    String json = current.toString();
                    JsonNode vendor = mapper.readTree(json);
                    String companyProductName = vendor.path("company_product_name").asText("");
                    String matchName = vendor.path("match_name").asText("");
                    String ratings = vendor.path("ratings").asText("0.0");
                    String companyDescription = vendor.path("company_description").asText("");
                    String complianceDetails = vendor.path("compliance_details").toString();
                    vendors.add(new SearchResponse.VendorEntry(
                            companyProductName, matchName, ratings, companyDescription, complianceDetails));
                    log.info("Parsed vendor: {}", matchName);
                } catch (Exception e) {
                    log.warn("Failed to parse vendor JSON: {}", e.getMessage());
                }
            } else if (inObject) {
                // Fragment like: company_product_name":"B&C Steel",
                // Need to add quotes around key if missing
                if (!s.startsWith("\"")) {
                    s = "\"" + s;
                }
                // Remove trailing comma if present
                if (s.endsWith(",")) {
                    s = s.substring(0, s.length() - 1);
                }
                if (current.length() > 1) {
                    current.append(",");
                }
                current.append(s);
            }
        }

        return vendors;
    }
}
