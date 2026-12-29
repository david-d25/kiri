-- The baseline doesn't say where to install the extension, so in a new database it lands in "main", where the
-- application doesn't look for its types. Where the extension existed before the baseline, it is in "public" already.
do $$
begin
    if exists (
        select 1
        from pg_extension e
        join pg_namespace n on n.oid = e.extnamespace
        where e.extname = 'vector' and n.nspname = 'main'
    ) then
        alter extension vector set schema public;
    end if;
end
$$;
