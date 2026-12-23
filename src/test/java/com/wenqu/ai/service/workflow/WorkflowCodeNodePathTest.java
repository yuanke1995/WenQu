package com.wenqu.ai.service.workflow;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkflowCodeNodePathTest {

    @Test
    void replacesContractInputsPathWithUniquePath() {
        String code = "line = open('/tmp/wf_inputs.json').read()\nprint(line)";
        assertEquals("line = open('/tmp/wf_inputs_abc.json').read()\nprint(line)",
                WorkflowCodeNode.patchInputsPath(code, "/tmp/wf_inputs_abc.json"));
    }
}
