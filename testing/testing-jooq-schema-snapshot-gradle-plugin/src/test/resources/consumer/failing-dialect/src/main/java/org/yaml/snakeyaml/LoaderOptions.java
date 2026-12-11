package org.yaml.snakeyaml;

import com.example.failing.WorkerOnlyException;

/** Stands in for SnakeYAML's class of this name, which is created outside the block that catches SnakeYAML's failures. */
public class LoaderOptions {

    public LoaderOptions() { throw WorkerOnlyException.create("LoaderOptions failed"); }

    public void setAllowDuplicateKeys(boolean allowDuplicateKeys) {}
}
