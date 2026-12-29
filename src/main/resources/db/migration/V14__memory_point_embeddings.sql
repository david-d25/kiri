-- Memories are searched by their own text too, not only by keys. Filled in the background, see MemoryEmbeddingBackfill.
alter table main.memory_points
    add column embedding_model_id bigint references main.embedding_models(id) on update cascade,
    add column embedding vector(2000);
create index idx_memory_points__embedding on main.memory_points using hnsw (embedding vector_cosine_ops);
