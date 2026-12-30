-- Both foreign keys were on the same columns, so a pinned message had to be in both tables at once and messages about
-- pinning could never be saved. Give inaccessible messages columns of their own.
do $$
declare
    constraint_name text;
begin
    for constraint_name in
        select conname
        from pg_constraint
        where conrelid = 'telegram.messages'::regclass
          and confrelid = 'telegram.inaccessible_messages'::regclass
          and contype = 'f'
    loop
        execute format('alter table telegram.messages drop constraint %I', constraint_name);
    end loop;
end
$$;

alter table telegram.messages
    add column pinned_inaccessible_message_chat_id bigint,
    add column pinned_inaccessible_message_message_id bigint,
    add foreign key (pinned_inaccessible_message_chat_id, pinned_inaccessible_message_message_id)
        references telegram.inaccessible_messages(chat_id, message_id) on update cascade;
