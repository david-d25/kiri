import {UseQueryResult} from "@tanstack/react-query";
import {useFetch} from "@/hooks/apiHooks";
import {MemoryAgentPromptsDto} from "@/lib/api/types/memory/MemoryAgentPromptsDto";

export function useBuiltInMemoryAgentPrompts(): UseQueryResult<MemoryAgentPromptsDto, Error> {
    return useFetch<MemoryAgentPromptsDto>(
        ['memory-agent', 'built-in-prompts'],
        '/memory-agent/built-in-prompts',
        undefined,
        { staleTime: Infinity }
    );
}
