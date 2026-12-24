# Bring your own AI

People connect the AI they already have, with their own key, and it becomes an assistant for their maps.
Orbit talks to it straight from the device: there's no Orbit server or account in between.
The assistant stays hidden until an AI is connected, so people who don't want AI never see it.

## Connecting an AI

- **Settings → Assistant** says first what connecting means: Orbit talks to the AI straight from the device, with the person's own key; the key is encrypted on the device, never backed up, and sent only to that AI; what's asked, and what the assistant reads from maps, goes to that AI under its terms; and every step it takes shows.
  Settings' Assistant row says "Connect your own AI" until one is, then the default AI and how many more there are.
- **Every maker connects with a key; there are no sign-ins.**
  Claude (Anthropic), ChatGPT (OpenAI), Gemini (Google), Grok (xAI), Mistral, DeepSeek, Kimi (Moonshot AI), OpenRouter, or another OpenAI-compatible server (Groq, Z.ai, Qwen, or a server of one's own), each with a line on who makes it and where its key comes from.
  "Get a key" opens the maker's key page in a browser tab.
  For Claude Max, Ultra and Team, Google AI Pro and Ultra, and Mistral's plans, a line says how the plan's API credits are spent through a key.
  Makers with an address in more than one region (Mistral, Grok, Kimi) let you pick where it answers.
  An Anthropic key that works in several workspaces asks for the workspace's id; a key pasted into that field by mistake is cleared from it at once, saying so, and keyboards don't learn what's typed there.
- **Another, OpenAI-compatible** takes an `https://` address (typed without its scheme, it's taken as `https://`) and a key only if the server takes one.
  Its certificate has to come from a public authority, since the device trusts no other, and a plain `http://` address is refused, saying that anyone on the network could read the key and the maps.
- **The key is checked before it's kept:** Orbit lists the models it can use, then offers them with the maker's recommended one chosen, each with a line (Recommended, Fast and capable, The fastest…), the rest behind "more models" with a field to find one.
  "More models" lists the newest first where the maker says when each was made (Claude, ChatGPT, Grok, and most servers that list models), so Claude Fable 5.2 comes before 5.1; makers that give no dates (Gemini, DeepSeek) keep their own order, which isn't newest first.
  The models a maker recommends go by Orbit's names for them ("Kimi K3.1 Pro", their ids under them), whatever the maker lists them as; any other keeps its own name, or its id.
  A model chosen from "more models" keeps its maker's name once chosen, so it never turns into its id: the connection's Model row and the chip's menu say "Claude Fable 5.2", the chip "Fable 5.2", and TalkBack hears "Claude, Fable 5.2".
  It takes photos and PDFs as its maker's list says, as Claude Haiku 4.5 does; where the list says nothing of them (Gemini, ChatGPT, Grok), it takes no photos, as before.
  Choosing the same model again in Settings takes what its maker's list says of it now, as for a model chosen before Orbit kept what it reads.
  A server that lists no models lets its model be typed, in a field that, like the workspace's, empties itself of a key, or its start, as soon as one lands there.
  A server whose list has nothing in it says the key works and lets its model be typed the same way.
  A model a server lists with a key as its id, or holding part of the key it was sent, isn't offered, and one named with a key goes by its id: the connections are settings, which backups take.
- **A failure says what happened and how to put it right,** under the key's field: a key refused (with the maker's own words, any key in them masked), no credits left, a workspace needed, no connection, a server that isn't OpenAI-compatible, a certificate the device doesn't trust, a redirect Orbit didn't follow, an address Orbit can't use, a key with spaces inside.
- **What goes where** is said beside the key: what's asked, and what the assistant reads from maps, goes to the maker under its terms, and makers keep what they receive for a while, at least to watch for abuse.
  For Gemini, it also says that on its free tier people at Google may read what's sent, and that Google asks not to send anything sensitive.

## The key, kept safe on screen

- The key's field is masked, with a toggle that shows it while the keyboard stays a password keyboard, and with Paste.
- Keyboards are asked not to learn what's typed there, and password managers are kept out, so none offers to save it.
- While the key is hidden, accessibility services read dots, as with Android's own password fields.
- While a key can be typed, screenshots, screen recordings, casting and Recents show nothing of Orbit, on every version of Android.
- Copying or cutting from the field does nothing.
- A key is never saved state: turning the device keeps a half-typed key, but leaving the screen, or Android closing Orbit, loses it.
- After a pasted key is checked, Orbit clears the clipboard if it still holds that key, and says "Cleared the clipboard", also for a key pasted over another; keyboards' own clipboard histories are out of its reach.
- Cancelling, going back or closing the sheet while a key is being kept never leaves it on the device: the connection is undone, and its key with it.
- Once kept, a key shows only as its beginning and last four characters (`sk-…a1b2`): never whole again, and never copyable.

## The AIs connected

- **Several can be connected;** one is the default, which new conversations use.
- **A connection's sheet** changes its model (from the models its key lists, or typed for a server that lists none), its name (empty goes back to its model's), and its key, checked before it replaces the old one; makes it the default; and disconnects it, which deletes its key from the device.
  A key pasted into its name by mistake is cleared from the field, saying so, and never kept as a name.
  A new address, or another region, needs its key again: a key goes only to the address it was made for.
  The old key stays until the new address is saved: one that can't be saved changes nothing, and says so.
  A disconnect whose connection can't be taken out of the settings has still deleted its key, says so, and finishes when Disconnect is tapped again.
  A key's last characters that can't be written show as "…", never the old key's.
- **A model an earlier version kept that was a key** goes from the settings as Orbit starts, or the next time its key is used when it holds that key; its Model row then says "Choose a model", and so does a question asked of it, until one is chosen.
- **An AI whose key isn't on the device,** as after moving to a new one, says "Add the key again", and "Added the key" once it's back.
- **A server connected without a key** says "No key".

## What it may do

- Read your other maps (on), change other maps and make new ones (on: every change shows, and can be undone), search and read the web (on), and private maps while unlocked (off; on, those conversations are never kept).
- The web's line says what it costs, without alarm: the makers charge for each search, and what's read adds to an answer's tokens.
- Changing other maps needs reading them, so its switch waits for that one.
- With a Gemini AI connected, a line under private maps says that on its free tier a private map's words could be read at Google.

## The assistant on a map

- **The sparkle** sits among the map's own buttons in the toolbar, and in the rail on a phone on its side, once an AI is connected; Ctrl+I opens it too, and the list of shortcuts names it.
  On a private map it shows only when Settings → Assistant lets the assistant read private maps, and the map is unlocked.
  With the panel closed, a dot on it says a question of the assistant's is waiting, and it pulses gently while the assistant works.
  Where the toolbar has no room for it, it waits in the toolbar's ⋮, the first of the map's tools to, and the ⋮ shows its dot and its pulse.
- **The panel** is a sheet resting at half height on a phone, the map gliding into the room above it so every change shows as it's made, and stands beside the map where the other panels do, on tablets and phones on their side.
  Tapping its field raises the sheet; sending lowers it again, and the keyboard goes, so the map shows the answer changing it.
  What the map says, as Undo's "Took back the assistant's changes", shows above the field, never over it.
  Beside the map on a phone on its side, the panel rises over the top bar with the keyboard, its field just above it, and never shows under the status bar: what rises past the top bar, as its title, is cut off there.
- **"Ask the assistant"** in an idea's long-press menu opens the panel about that idea: a chip over the field names it, the field asks about it, and the question tells the AI which idea it is; the chip's × lets it go.
- **The header** names the model the conversation goes on with, in a chip that switches it for this conversation alone: its menu lists each AI connected with its maker's recommended models, each with its line, the one in use marked, and opens Settings → Assistant.
  Another model of the same AI goes on with the conversation as it is, without connecting it again.
  The chip names the model picked, which the next question goes to (a turn already running goes on with its own), beside its maker's mark: by a short name where the AI's adds nothing ("K3.1 Pro Highspeed", "Opus 5.5", "V4.1 Flash"), else whole ("Mistral Small 4", "Gemini 4 Hydrogen"); one chosen from "more models" by its maker's name, short the same way ("Fable 5.2"); and a model Orbit has no name for by its id.
  TalkBack hears the AI and the model ("Kimi, K3.1 Pro Highspeed"), and holding the chip, or a mouse over it, shows them.
  Beside the map on a screen that isn't short, the chip has a row of its own under the title, so the whole name shows, and the header keeps its height whichever model is picked; on a phone's sheet and on a phone on its side, it shares the title's row.
  The conversation's menu starts a new conversation, deletes this one (asking first), and opens the map's earlier ones, newest first.
  "Assistant" stays whole: short of room on a phone on its side, the chip's name ends with an ellipsis first.
  The panel opens on the map's latest conversation, or the one whose turn is still running.
  A map has one turn at a time: while one runs, its conversation stays on show, and another waits for it, so no two turns' changes cross.
  That holds for a map a conversation on Home or another map is changing too: its panel's field says "The assistant is changing this map in another conversation…" and Send waits, and a turn elsewhere doesn't change a map another conversation is working on.
  A change still landing from a conversation deleted meanwhile holds the map the same way, until it has landed.
- **Private:** a conversation that read a private map keeps Recents from showing Orbit, as a private map does, and as private maps lock, what's typed in its field, and the files added, go with it, as on a private map, those still being added too.
  New or Delete leaves what's typed beside such a conversation in the field as private as the conversation was, until it's sent or emptied.
  A phone that gets a screen lock locks its private maps, and their conversations go with them.
- **The start of a conversation** says what the assistant can do there, and that what's asked, and what it reads from the map, goes to the AI connected.
  It fits at half height, its title first, and, drawn tighter, beside the map on a phone on its side; its questions to start from take one row that scrolls sideways.
  Questions to start from fit the map and the idea in focus or asked about: "Summarize this map", "More ideas for Flights", "Organize Flights", "Find sources for Flights" where the AI can search the web, and "Turn this into a plan with dates".
  On a map that can only be looked at, it says the AI can read it but not change it, and offers only questions that read; on a private map, it says the conversation isn't kept.

## The assistant on Home

- **The sparkle** sits in Home's top bar once an AI is connected, with the same dot and pulse; Ctrl+I opens it too.
- **Over your maps:** a sheet over the list on a phone, resting at half height; a panel beside the list on a phone on its side, rising over the top bar with the keyboard so its field stays above it, as the map's does, the list's cards flowing into the room beside it with the +; and a pane beside the list on a tablet, in the map's place, its conversation kept to a width that reads well.
  Sending lowers the sheet, and the keyboard goes, as on a map.
- **Home has conversations of its own,** with the same header, menu, steps, Undo and field ("Ask about your maps…"); a step names the map it read or changed.
- **The start of a conversation** says what the assistant can do with your maps, as Settings → Assistant lets it: find, read and make them; only find and read them; or, when it may read only the map you're on, that it can't see them here, with a way to Settings.
  "Make a map about…", "What did I plan for…" and "Find the map where…" go in the field for you to finish, the keyboard coming up.
- **A map it makes or opens opens on screen,** and the conversation goes on in that map's panel, with the turn still running, the ideas flying in as they're added; a question asked there is about that map, and the conversation stays where it began.
  It's always the conversation whose turn opened the map, however many others run on Home meanwhile; and no map opens in the middle of a presentation or a study session: a map it makes then is made, and stays closed.
  The sheet over the list gives way to the map; on a tablet, the map takes the pane's place beside the list.
  While the turn runs, it's that map's: its question shows as the dot on the map's sparkle, the map's panel opens on it, and no other turn starts there.
  A tap on a step on Home opens its map at the idea, the conversation going on there the same way.
- **Undo** of a turn on Home puts back each map it changed, and sends a map it made to the trash, while they're as it left them, offering it back over the assistant ("Deleted “Oaxaca” · Undo", or, for several, "Deleted 3 maps · Undo", which brings them all back); in the made map's own panel, Undo sends it to the trash too, back to Home, which offers it back.
  The turn's line counts the maps it made, and the ideas it changed in others: "Made 1 map · Changed 4 ideas".

## Making a map with the assistant

- **"Make it with the assistant"** leads New map once an AI is connected, and Home's + menu has it as "With the assistant".
- **Describe the map,** and add photos or files if you like, as the panel's field takes them (a PDF asked about first); it says what goes to the AI.
- **Make the map** makes it at once with only its center, titled from the description's first line, and opens it with the panel at half height: the description goes as the first question, the assistant fills the map in, and renames the center when it can name it better.
  If Orbit stops before it's asked, or it can't go yet, as while a turn runs on the map, the description isn't lost: it's kept until it's asked and kept with its conversation, and the map's panel offers it again in its field, when the field is empty, until you send it or empty the field (a question to start from asked beside it leaves it there); it goes with its map, once that's deleted for good.
- **The map was made for the question:** the turn's line says "Made 1 map", and its Undo sends the map to the trash, as any map a turn made, while it's as the turn left it.
  Once you changed the map before the assistant first did, as typing in it first, or asking something else that changed it, the turn changes it as any map, and its Undo puts back what you had.

## The conversation

- **Your questions** are tonal bubbles at the end, with the files they took; **the assistant's answers** are markdown on the panel, streaming as they come.
  `#idea` links fly the map to that idea, and `orbit:` links open the map they name.
  A web picture an answer names shows as a link to it, never loaded on its own: loading it would send whatever its address carries to that site with no tap.
  The pages an answer drew on follow it as sources, as the makers ask.
- **Each step shows as a row** under the words that called it, with an icon and a sentence: "Read the map", "Found 3 ideas for “Oaxaca”", "Added 4 ideas under “Flights”", "Renamed “Hotels” to “Stays”", "Moved “Hotels” under “Budget”", "Put “Visa” first under “Plans”", "Moved “Visa” within “Plans”", "Gave “Bus” the 🚌 icon", "Took the icon off “Bus”", "Removed “Food” and 2 ideas under it", or, on another map, "Added 2 ideas, in “Budget”".
  A change to an idea's status, priority or date alone says what it is now: "Marked “Swim” done", "Marked “Swim” not done" (a done idea set to do again, or its status taken off), "Marked “Swim” in progress", "Marked “Swim” blocked", "Gave “Swim” the status “waiting”", "Gave “Swim” priority 1", "Set “Swim” for Fri, Nov 20", "Took the date off “Swim”".
  A step that's running shows the app's loading indicator; one that you said no to, or that Stop came before, says what it didn't do, "Didn't add ideas", and one that didn't work what it tried, "Tried to add ideas", since a change may land partway, and why under it.
  That says what went wrong in a few words: "That idea isn't on the map", "It wasn't clear which idea was meant", "That idea is on another map", "The assistant left something out", "The assistant sent something Orbit doesn't take", "Orbit couldn't read the ideas as written", "The map can't be arranged that way", "The map can't change right now", "That map isn't open", "Orbit only uses web addresses from this conversation", "One answer can only use a few web addresses", "Orbit couldn't get that from the web", "Orbit couldn't find that file", "Orbit doesn't have that tool", "It took too long", "Orbit was interrupted", "Orbit couldn't do that", "That map isn't here", "Orbit couldn't read that map", "The assistant isn't allowed to do that" or "The map couldn't be changed"; only what Orbit can't tell says "Something went wrong".
  The AI is told more, in words it can act on, and can try again; Orbit logs why each step didn't work, without the map's words or the key.
  A tap on a change flies the map to where it shows, lowering the sheet: ideas added, to the idea they went under, with them around it; an idea moved, to the idea it's under now, among its new siblings; ideas put in order or removed, to the idea whose ideas they were; any other change, to its idea.
  A step on another map opens that map there, around the idea ideas went under or moved to, by its name, as on the map itself, and Back comes back to the idea that was in focus, with the panel open on the same conversation.
  While a turn runs, a change made away from what's on screen (the idea in focus, its planets and their moons) flies the map to it as it lands, as a tap on its step would; once you move the map during the turn (a touch, a key, a mouse wheel, or a flight of your own, as with TalkBack), it stays where you put it.
  While nothing else shows, "Thinking…" says it's working, with the AI's summary of its thinking where the AI gives one (Claude, ChatGPT, Gemini, Grok); an AI that sends its raw reasoning instead (Kimi, DeepSeek, Mistral, OpenRouter's models, a server of your own), which reads like notes to itself, shows only how long it has been thinking ("For 12 seconds"), and its reasoning still goes back to it.
  Claude is asked for its summary on every model its maker's list says can give one, which leaves out Claude Haiku 4.5 and Opus 4.5 and a model typed in; until a summary comes, or when none does, "Thinking…" says how long it has been thinking, with every AI.
  An answer shows as it streams a few times a second, all that came meanwhile at once, and ends as soon as the AI says it's done, though its server keeps the connection open after (`[DONE]`, as a server of your own may).
  While nothing at all has come back on a request for 20 seconds, as a busy model can keep one a minute or more before its first word, it says "Waiting for Kimi…" instead, naming the AI the turn went to, with how long since the request went ("For 48 seconds"), until anything comes; a stream that pauses once it has begun keeps what it showed.
- **A question waits in the conversation** with two answers: letting it change another map ("Let the assistant change “Budget”?", once a conversation for each map), sending a file Orbit can't clean as it is, saying what it may carry, and going on with a turn past 250,000 tokens ("This answer has taken 300K tokens so far. Go on?"), since each step sends the whole conversation again.
  A file's question names the AI that gets it, the one the answer goes on with, even after you pick another in the chip for the next question.
- **A turn that changed maps ends with** "Changed 6 ideas" and Undo, counting each idea once, however many of its changes the turn made (moved and given an icon, it's one idea changed; added, then changed, one; changed, then removed, one), and the ideas it added, then removed, not at all, since they leave nothing behind: four added, one marked done and the other three removed is "Changed 1 idea".
  Undo is offered while every map it changed is still as it left it, and nothing else changed it between the turn's own changes: Undo never takes back your edits, however long ago the turn was, after leaving the map or Orbit closing.
  A turn that only added ideas and removed them again changed nothing, and offers no Undo.
  Undo puts each back as it was before the turn, as one change of its own that the map's own Undo takes back in turn, keeping the map as it was in its history first; a map the turn made goes to the trash, unless it changed since, when it stays, saying why.
  Once a map has changed since, or if that isn't known, the turn offers the version history of the map that changed instead (named when it's another map, which opens with its history), where "Before the assistant's changes" has it; once taken back, the turn says so for good.
- **Each turn shows the tokens it took,** as the AI's maker counts them, without prices, which change and would be wrong, at the end of its line; when the version history names another map, the history goes on a line of its own under it, so nothing breaks across lines.
  A turn stopped before its maker said what it used (Kimi says so only at the end of an answer) shows an estimate from what was sent and what came back, marked as one: "Stopped · about 12K tokens".
  Claude says what the question took as its answer begins, which a turn stopped while it thinks counts as it is, estimating only what came back.
  Stopping ends the turn, so the 250,000-token question, which a turn asks as it goes, never meets an estimate; nothing adds turns' tokens together yet.
  Gemini's thinking, and what its search added, count with its answer and its question, as Gemini bills them, in the turn's tokens and in the 250,000-token question.
- **How a turn ended** shows under it when it stopped short: stopped, declined by the AI, out of room (ask it to go on), too long for the AI (start a new conversation), or past its 40 steps; when it changed nothing, on its line, its tokens at the end ("Stopped · 2.1K tokens").
  A conversation too long for the AI ends that way whether the answer ran out of room in it or the AI refused the question for its length ("prompt is too long", "maximum context length" and the like, from every maker whose words Orbit knows), since Try again would only be refused again.
- **What went wrong** says how to put it right, in Settings' words: a key refused, no credits or an address that isn't the AI's lead to Settings → Assistant; no connection, a dropped connection or a busy AI to Try again, which goes on from where the turn stopped; too many requests to waiting a minute.
  Too many requests, and a busy AI, also offer another model where the chip's menu has one, since switching often works where waiting doesn't: "Choose a model" opens the menu, and Try again goes on with the model picked.
  What went wrong names the AI that answered, whichever the chip has picked since.
  A request the AI refused shows its own words under that, as Settings does ("Claude said: “…”").
  When Claude refuses the conversation's earlier thinking (a signature it can't check, which it would refuse every time), Orbit asks once more without the conversation's thinking, its words and steps kept, and the conversation goes on that way from then on, so no later question fails for it.
  The words an answer had said as the connection dropped stay, as Stop keeps them; Try again asks for that answer again in their place.
  A server that quotes the key it was sent has it masked wherever the answer keeps it, an answer stopped or cut short, the pages it cites and Google's search suggestions included, and as it shows on screen.
  A server that sends more at once than any AI does (a list of models, or a line or a piece of an answer, past 8 MB) is stopped there, saying so ("sent more at once than Orbit can read"), before it can fill the device's memory.
  Words cut short, by Stop, a dropped connection or no more room, show without markdown left open where they stopped: a bold heading cut off still shows bold, never its asterisks.
  A question on a private map the assistant may not read isn't sent, says so, and goes back to the field.

## The field

- "Ask about this map…", growing to six lines; Ctrl+Enter sends from a keyboard.
- **Photos and files** come from the system's pickers, as chips over the field that a tap removes, a picture's with a small thumbnail of it, as in the question's bubble once it's asked; a photo the picker names only by its number ("1000000023.jpg") is called "Photo": pictures go cleaned and no bigger than the makers read (1568 px), and text files (notes, markdown, CSV, JSON) as their words, the field saying when a long one goes only in part.
  Each goes to the AI by a name Orbit gives it, never its own, which can say where and when a photo was taken or what a screenshot shows: "Photo 1.jpg", "Document 1.pdf", numbered in the conversation, in Orbit's language ("Foto 1.jpg", "Documento 1.pdf").
  The AI is told them with the question, so "put this photo on Picnic" finds it; on the phone, the question's bubble and the steps say the file's own name ("Put “Photo” on “Picnic”", "Attached “Trip itinerary.pdf” to “Picnic”"), and it goes onto the idea with it.
  A PDF goes as it is, only once you say yes to sending it, which asks first, saying what it may carry; to a model that sees pictures but doesn't read PDFs, as its first pages' pictures, the bubble keeping the PDF's own name.
  A video or sound, a file of another kind or too big, or one the AI connected can't take (a picture, to a model that doesn't see them), says so.
  Files are read one at a time, and a question's come to at most 64 MB of your own, and 20 MB as they go to the AI: one past that says so.
  Send, Ctrl+Enter and the questions to start from wait while a file is still being added, or waits for your yes, so a question never goes without one the field shows.
  Switched to a model that doesn't take a file the field has, as one that doesn't see pictures, the file comes off the question, saying so; the conversation's earlier pictures stay in it, and that model is told they weren't sent.
- **The microphone** listens through the device's speech recognition, as Talk does, the words joining the field as sentences; with only another app's listening screen, that hears it; without either, the keyboard's microphone is the way, which it says.
  It stops at once as you leave Orbit, and as private maps lock with what you're asking about one, leaving out the words being said, and it doesn't listen again by itself.
- **One action at the field's end:** the microphone while it's empty, Send once it holds a question, so its words take one line in every language, and Stop while the assistant works: the calls still to come aren't made, and a change already on its way finishes first, "Stopping…" meanwhile.

## What it can do

- **Find your maps:** it lists them, with their tags and how many ideas each has, and searches their words as Home's search does, finding each idea with where it is.
- **Make a map:** with its title, its icon and its first ideas, opening it when you ask.
- **Open a map,** at an idea, as a tap on its card does.
- **Link maps:** it links an idea of the map on screen to another map, or to an idea in it, and makes a branch a map of its own, as the long-press menu does, with Undo there.
  The turn's own Undo takes a branch made a map of its own back too: the branch returns, and the new map goes to the trash while it's as it was made.
- **Read the web:** a page whose address came from you, a map, a file, a search or a page it read, only on the public internet and over HTTPS, and a few a turn; and, where the AI has one, its maker's own web search, which shows its sources (Gemini's waits until Orbit can show what Google asks).
- **Pictures from the web** go on an idea as a copy kept in the map, cleaned of everything but the picture.
- **Files:** you can add pictures, PDFs and text files to a conversation; pictures go cleaned and made smaller, a long text cut, saying so, and a PDF only once you say so; a file the AI connected can't take isn't offered.
  On an idea, it puts your own file, not the copy the AI saw, with its own name: from then on it's part of the map like any other file, and the assistant reads it, name and all, as it reads the map.
  It looks at a map's own pictures and files, asking first for one Orbit can't clean, and puts a file from the conversation on an idea, counted against the map's room.
  A file or a link it puts on an idea is one of the turn's changes, as a picture is: no message of its own, and the turn's Undo takes it off with the rest.
- **Undo** of a turn sends the maps it made to the trash, as long as they're as it left them, a link it made into one included.
- **Changing another map** is asked first, once a conversation.
- **Private maps stay out** unless Settings lets them in and they're unlocked, and even then it lists or searches them only when your question needs them: a conversation that reads one is never kept, goes on without the web, and every map it makes is private.

## Conversations

- They're kept on the device only, a list for each map, until deleted.
- Settings → Assistant deletes them all, asking first.
