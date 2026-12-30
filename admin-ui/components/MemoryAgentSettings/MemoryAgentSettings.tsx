import s from "./MemoryAgentSettings.module.scss";
import Container from "@/components/Container/Container";
import SettingToggle from "@/components/SettingToggle/SettingToggle";
import InfoPanel from "@/components/InfoPanel/InfoPanel";
import LoadingOverlay from "@/components/LoadingOverlay/LoadingOverlay";
import ChatCompletionModelSelector from "@/components/ChatCompletionModelSelector/ChatCompletionModelSelector";
import FormLabel from "@/components/FormLabel/FormLabel";
import NumberInput from "@/components/NumberInput/NumberInput";
import TextArea from "@/components/TextArea/TextArea";
import Button from "@/components/Button/Button";
import {FormSettingDescriptor, useSettingsFormState} from "@/hooks/useSettingsFormState";
import {useBuiltInMemoryAgentPrompts} from "@/hooks/memoryAgent";
import {MemoryAgentPromptsDto} from "@/lib/api/types/memory/MemoryAgentPromptsDto";

export default function MemoryAgentSettings() {
    const builtInPrompts = useBuiltInMemoryAgentPrompts();
    return (
        <div className={s.root}>
            <Container>
                <div className={s.column}>
                    <h2>Memory agent</h2>
                    <div className={s.thin}>
                        <SettingToggle settingKey="agent.memoryAgent.enabled" label="Recall memories in the background"/>
                    </div>
                    {builtInPrompts.error && (
                        <InfoPanel type={'error'}>{builtInPrompts.error.message}</InfoPanel>
                    )}
                    {builtInPrompts.data && <MemoryAgentForm builtInPrompts={builtInPrompts.data}/>}
                </div>
            </Container>
        </div>
    );
}

function MemoryAgentForm({ builtInPrompts }: { builtInPrompts: MemoryAgentPromptsDto }) {
    const {
        settings,
        loading,
        anyError,
        anyChanged,
        clearErrors,
        save,
        reset
    } = useSettingsFormState({
        modelHandle:   { key: "agent.memoryAgent.modelHandle", defaultValue: "anthropic/claude-haiku-5-5" },
        maxWaitMs:     { key: "agent.memoryAgent.maxWaitMs", defaultValue: 2500 },
        // An empty setting means the built-in prompt
        queriesPrompt: { key: "agent.memoryAgent.prompts.queries", defaultValue: builtInPrompts.queries },
        selectPrompt:  { key: "agent.memoryAgent.prompts.select", defaultValue: builtInPrompts.select },
        corePrompt:    { key: "agent.memoryAgent.prompts.core", defaultValue: builtInPrompts.core },
    });

    const disabled = loading || !!anyError;

    function onCancel() {
        if (loading) return;
        reset();
        clearErrors();
    }

    function renderPrompt(setting: FormSettingDescriptor<string>, label: string, rows: number) {
        return (
            <TextArea
                value={setting.value}
                onChange={setting.setValue}
                disabled={disabled}
                label={<FormLabel changed={setting.isChanged}>{label}</FormLabel>}
                autocorrect={'off'}
                autocapitalize={'off'}
                spellcheck={false}
                rows={rows}
            />
        );
    }

    return (
        <div className={s.column}>
            {anyError && (
                <InfoPanel type={'error'}>{anyError.message}</InfoPanel>
            )}
            <LoadingOverlay loading={loading}>
                <div className={s.column}>
                    <ChatCompletionModelSelector
                        className={s.thin}
                        modelHandle={settings.modelHandle.value}
                        onChange={model => model && settings.modelHandle.setValue(model.handle)}
                        label={<FormLabel changed={settings.modelHandle.isChanged}>LLM</FormLabel>}
                    />
                    <NumberInput
                        className={s.thin}
                        value={settings.maxWaitMs.value}
                        minValue={0}
                        maxValue={30000}
                        step={100}
                        onChange={value => settings.maxWaitMs.setValue(value || 0)}
                        label={
                            <FormLabel changed={settings.maxWaitMs.isChanged}>
                                How long the main agent may wait for memories, ms
                            </FormLabel>
                        }
                    />
                    {renderPrompt(settings.queriesPrompt, "How to search the memory", 12)}
                    {renderPrompt(settings.selectPrompt, "How to choose from the found memories", 12)}
                    {renderPrompt(settings.corePrompt, "What to tell the main agent", 6)}
                    <span className={s.hint}>Clear a prompt and save to return to the built-in one.</span>
                </div>
            </LoadingOverlay>
            <div className={s.row}>
                <Button colorAccent={'primary'} disabled={!anyChanged || loading} onClick={save}>
                    Save
                </Button>
                {anyChanged && (
                    <Button onClick={onCancel} disabled={loading}>Cancel</Button>
                )}
            </div>
        </div>
    );
}
