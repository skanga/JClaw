# Tool Execution Loop - Agentic Behavior

## Overview

JClaw implements a full **agentic tool execution loop**. The agent can:
1. Call the LLM
2. Receive tool calls
3. Execute tools
4. Feed results back to the LLM
5. Repeat until the LLM provides a final answer

## How It Works

### The Iteration Loop

```
User Message → LLM Call → Tool Calls? → Execute Tools → Add Results → LLM Call → ...
                               ↓ No
                         Final Answer
```

### Detailed Flow

```java
1. User sends message
2. Add to conversation history
3. LOOP (max 10 iterations):
   a. Call LLM with messages + available tools
   b. If NO tool calls:
      - Return LLM response as final answer
      - EXIT loop
   c. If YES tool calls:
      - Add assistant message with tool_calls to history
      - Execute each tool
      - Add tool result messages (role="tool") to history
      - Continue to next iteration
4. Save conversation
5. Return final answer
```

## Example Execution

### User Request
```
"What files are in the current directory and what's in README.md?"
```

### Iteration 1
**LLM Call:**
```json
{
  "messages": [
    {"role": "user", "content": "What files are in the current directory and what's in README.md?"}
  ],
  "tools": ["list_dir", "read_file", ...]
}
```

**LLM Response:**
```json
{
  "content": "Let me check that for you.",
  "tool_calls": [
    {"id": "call_1", "name": "list_dir", "arguments": {"path": "."}}
  ]
}
```

**Tool Execution:**
```
list_dir({"path": "."}) → "README.md\nsrc/\ntarget/\npom.xml"
```

**Messages After Iteration 1:**
```json
[
  {"role": "user", "content": "What files are..."},
  {"role": "assistant", "content": "Let me check...", "tool_calls": [...]},
  {"role": "tool", "content": "README.md\nsrc/...", "tool_call_id": "call_1"}
]
```

### Iteration 2
**LLM Call:**
```json
{
  "messages": [
    {"role": "user", "content": "What files are..."},
    {"role": "assistant", "tool_calls": [...]},
    {"role": "tool", "content": "README.md\nsrc/..."}
  ]
}
```

**LLM Response:**
```json
{
  "content": "I can see the files. Let me read README.md.",
  "tool_calls": [
    {"id": "call_2", "name": "read_file", "arguments": {"path": "README.md"}}
  ]
}
```

**Tool Execution:**
```
read_file({"path": "README.md"}) → "# JClaw\n\nUltra-lightweight..."
```

### Iteration 3
**LLM Call:**
```json
{
  "messages": [
    ...previous messages...,
    {"role": "assistant", "content": "Let me read...", "tool_calls": [...]},
    {"role": "tool", "content": "# JClaw\n\n...", "tool_call_id": "call_2"}
  ]
}
```

**LLM Response:**
```json
{
  "content": "The directory contains: README.md, src/, target/, and pom.xml.\n\nThe README.md file describes JClaw as an ultra-lightweight...",
  "tool_calls": []
}
```

**Final Answer** (no tool calls, loop exits):
```
"The directory contains: README.md, src/, target/, and pom.xml.

The README.md file describes JClaw as an ultra-lightweight..."
```

## Configuration

```yaml
agents:
  defaults:
    max_tool_iterations: 10  # Maximum loop iterations
```

Default: 10 iterations

## Safety Features

### Max Iterations
Prevents infinite loops if LLM keeps requesting tools:
```java
private static final int MAX_ITERATIONS = 10;
```

If reached, returns:
```
"I've completed the requested operations but reached the iteration limit."
```

### Tool Error Handling
```java
try {
    result = tool.execute(args);
} catch (Exception e) {
    result = ToolResult.error("Tool execution failed: " + e.getMessage());
}
```

Errors are fed back to LLM as tool results, allowing it to:
- Try a different approach
- Ask user for clarification
- Provide helpful error message

### Unknown Tools
```java
if (tool == null) {
    result = ToolResult.error("Tool not found: " + toolName);
}
```

LLM receives error and can:
- Apologize to user
- Try a different tool
- Explain limitation

## Message Format

### Assistant Message with Tool Calls
```json
{
  "role": "assistant",
  "content": "Let me check that for you.",
  "tool_calls": [
    {
      "id": "call_abc123",
      "name": "read_file",
      "arguments": {"path": "file.txt"}
    }
  ]
}
```

### Tool Result Message
```json
{
  "role": "tool",
  "content": "File contents here...",
  "tool_call_id": "call_abc123"
}
```

## Logging

The loop provides detailed logging:

```
DEBUG: LLM iteration 1/10
INFO:  LLM requested 2 tool call(s): [list_dir, read_file]
INFO:  Executing tool: list_dir({"path":"."})
DEBUG: Tool list_dir result: README.md\nsrc/...
INFO:  LLM iteration 2/10
INFO:  LLM responded without tool calls (iteration 3)
INFO:  Agent loop completed in 3 iterations
```

## Testing

See `AgentLoopToolExecutionTest.java` for comprehensive tests:
- Single tool execution
- Multiple tool calls in one turn
- Sequential tool calls across iterations
- Max iteration limit
- No tool calls (direct answer)
- Tool error handling

## Performance

**Typical Scenarios:**
- Simple questions: 1 iteration (no tools)
- Single tool task: 2 iterations (request → execute → answer)
- Complex multi-step: 3-5 iterations
- Max safety limit: 10 iterations

**Token Usage:**
Each iteration consumes tokens for:
- Full conversation history
- Tool definitions
- Tool results
- LLM response

Monitor costs with complex multi-tool workflows.

## Best Practices

1. **Tool Design**: Make tool results concise but informative
2. **Error Messages**: Provide actionable error messages for the LLM
3. **Monitoring**: Watch iteration counts in logs
4. **Testing**: Test multi-step workflows to verify loop behavior
5. **Configuration**: Adjust `max_tool_iterations` based on use case

## Future Enhancements

Potential improvements:
- Parallel tool execution (when tools are independent)
- Streaming responses (show progress during iterations)
- Tool call batching optimization
- Token budget tracking per iteration
- Conversation compression for long loops
