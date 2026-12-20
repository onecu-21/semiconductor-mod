// Shows a few bits of what a keyboard sends.
module keys(input [63:0] keys, input [8:0] key, output [3:0] arrows, output down, output [3:0] letter);
    assign arrows = keys[42:39];
    assign down = key[8];
    assign letter = key[3:0];
endmodule
