// Entry point, generated from the Elm module __ROOT_MODULE__.

// Angular's runtime compiler, which must be loaded before anything bootstraps: this project is
// built with plain Vite rather than the Angular build pipeline, so the one component template here
// is compiled at startup instead of ahead of time.
import "@angular/compiler";
import "zone.js";
import { bootstrap } from "@/elm/Browser";
import { unit } from "@/elm/Kernel";
import * as Root from "__ROOT_MODULE_PATH__";

void bootstrap(Root.__ROOT_VALUE__, unit);
